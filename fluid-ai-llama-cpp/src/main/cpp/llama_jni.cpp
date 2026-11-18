#include <jni.h>
#include "llama.h"

#include <algorithm>
#include <atomic>
#include <cstdint>
#include <cstring>
#include <memory>
#include <mutex>
#include <string>
#include <unordered_map>
#include <utility>
#include <vector>

namespace {

struct CancellationControl {
    std::atomic<bool> cancelled{false};
};

struct LoadedModel {
    llama_model * model = nullptr;
    llama_context * context = nullptr;
    const llama_vocab * vocab = nullptr;
    uint32_t context_tokens = 0;
    uint32_t batch_tokens = 0;
    std::mutex mutex;

    ~LoadedModel() {
        if (context != nullptr) {
            llama_free(context);
            context = nullptr;
        }
        if (model != nullptr) {
            llama_model_free(model);
            model = nullptr;
        }
    }
};

std::once_flag g_backend_init;
std::mutex g_registry_mutex;
std::unordered_map<jlong, std::shared_ptr<LoadedModel>> g_models;
std::unordered_map<std::string, std::shared_ptr<CancellationControl>> g_loads;
std::unordered_map<std::string, std::shared_ptr<CancellationControl>> g_requests;
std::atomic<jlong> g_next_model_handle{1};

void ensure_backend() {
    std::call_once(g_backend_init, [] {
        llama_backend_init();
    });
}

void throw_java(JNIEnv * env, const char * class_name, const std::string & message) {
    jclass type = env->FindClass(class_name);
    if (type != nullptr) {
        env->ThrowNew(type, message.c_str());
        env->DeleteLocalRef(type);
    }
}

std::string utf16_to_utf8(JNIEnv * env, jstring value) {
    if (value == nullptr) return {};
    const jsize length = env->GetStringLength(value);
    const jchar * chars = env->GetStringChars(value, nullptr);
    if (chars == nullptr) return {};

    std::string output;
    output.reserve(static_cast<size_t>(length) * 3);
    for (jsize i = 0; i < length; ++i) {
        uint32_t codepoint = chars[i];
        if (codepoint >= 0xD800 && codepoint <= 0xDBFF && i + 1 < length) {
            const uint32_t low = chars[i + 1];
            if (low >= 0xDC00 && low <= 0xDFFF) {
                codepoint = 0x10000 + ((codepoint - 0xD800) << 10) + (low - 0xDC00);
                ++i;
            }
        }
        if (codepoint <= 0x7F) {
            output.push_back(static_cast<char>(codepoint));
        } else if (codepoint <= 0x7FF) {
            output.push_back(static_cast<char>(0xC0 | (codepoint >> 6)));
            output.push_back(static_cast<char>(0x80 | (codepoint & 0x3F)));
        } else if (codepoint <= 0xFFFF) {
            output.push_back(static_cast<char>(0xE0 | (codepoint >> 12)));
            output.push_back(static_cast<char>(0x80 | ((codepoint >> 6) & 0x3F)));
            output.push_back(static_cast<char>(0x80 | (codepoint & 0x3F)));
        } else {
            output.push_back(static_cast<char>(0xF0 | (codepoint >> 18)));
            output.push_back(static_cast<char>(0x80 | ((codepoint >> 12) & 0x3F)));
            output.push_back(static_cast<char>(0x80 | ((codepoint >> 6) & 0x3F)));
            output.push_back(static_cast<char>(0x80 | (codepoint & 0x3F)));
        }
    }
    env->ReleaseStringChars(value, chars);
    return output;
}

jstring utf8_to_jstring(JNIEnv * env, const std::vector<uint16_t> & units) {
    return env->NewString(
        reinterpret_cast<const jchar *>(units.data()),
        static_cast<jsize>(units.size())
    );
}

bool append_complete_utf8(
    const std::string & bytes,
    std::vector<uint16_t> * utf16,
    size_t * consumed
) {
    size_t cursor = 0;
    while (cursor < bytes.size()) {
        const auto first = static_cast<uint8_t>(bytes[cursor]);
        uint32_t codepoint = 0;
        size_t width = 0;
        if (first <= 0x7F) {
            codepoint = first;
            width = 1;
        } else if ((first & 0xE0) == 0xC0) {
            codepoint = first & 0x1F;
            width = 2;
        } else if ((first & 0xF0) == 0xE0) {
            codepoint = first & 0x0F;
            width = 3;
        } else if ((first & 0xF8) == 0xF0) {
            codepoint = first & 0x07;
            width = 4;
        } else {
            utf16->push_back(0xFFFD);
            ++cursor;
            continue;
        }

        if (cursor + width > bytes.size()) break;
        bool valid = true;
        for (size_t i = 1; i < width; ++i) {
            const auto next = static_cast<uint8_t>(bytes[cursor + i]);
            if ((next & 0xC0) != 0x80) {
                valid = false;
                break;
            }
            codepoint = (codepoint << 6) | (next & 0x3F);
        }
        const bool overlong =
            (width == 2 && codepoint < 0x80) ||
            (width == 3 && codepoint < 0x800) ||
            (width == 4 && codepoint < 0x10000);
        if (!valid || overlong || codepoint > 0x10FFFF ||
            (codepoint >= 0xD800 && codepoint <= 0xDFFF)) {
            utf16->push_back(0xFFFD);
            ++cursor;
            continue;
        }

        if (codepoint <= 0xFFFF) {
            utf16->push_back(static_cast<uint16_t>(codepoint));
        } else {
            codepoint -= 0x10000;
            utf16->push_back(static_cast<uint16_t>(0xD800 + (codepoint >> 10)));
            utf16->push_back(static_cast<uint16_t>(0xDC00 + (codepoint & 0x3FF)));
        }
        cursor += width;
    }
    *consumed = cursor;
    return cursor == bytes.size();
}

bool load_progress_callback(float, void * userdata) {
    auto * control = static_cast<CancellationControl *>(userdata);
    return control != nullptr && !control->cancelled.load(std::memory_order_relaxed);
}

bool abort_callback(void * userdata) {
    auto * control = static_cast<CancellationControl *>(userdata);
    return control == nullptr || control->cancelled.load(std::memory_order_relaxed);
}

std::shared_ptr<CancellationControl> find_control(
    std::unordered_map<std::string, std::shared_ptr<CancellationControl>> & registry,
    const std::string & key
) {
    std::lock_guard<std::mutex> guard(g_registry_mutex);
    auto found = registry.find(key);
    return found == registry.end() ? nullptr : found->second;
}

std::shared_ptr<LoadedModel> find_model(jlong handle) {
    std::lock_guard<std::mutex> guard(g_registry_mutex);
    auto found = g_models.find(handle);
    return found == g_models.end() ? nullptr : found->second;
}

bool set_batch_tokens(
    llama_batch_ext * batch,
    const std::vector<llama_token> & tokens,
    size_t begin,
    size_t count,
    llama_pos start_position,
    bool output_last
) {
    llama_batch_ext_clear(batch);
    for (size_t i = 0; i < count; ++i) {
        const int32_t index = llama_batch_ext_add_token(batch, 0, tokens[begin + i]);
        if (index < 0) return false;
        const llama_pos position = start_position + static_cast<llama_pos>(i);
        if (!llama_batch_ext_set_pos(batch, index, &position)) return false;
        if (output_last && i + 1 == count &&
            !llama_batch_ext_set_output_logits(batch, index, true)) {
            return false;
        }
    }
    return true;
}

bool process_batch(
    llama_context * context,
    llama_batch_ext * batch,
    const std::shared_ptr<CancellationControl> & cancellation,
    std::string * error
) {
    if (cancellation->cancelled.load(std::memory_order_relaxed)) return false;
    const int32_t status = llama_process(context, LLAMA_PROCESS_TYPE_DECODE, batch);
    if (cancellation->cancelled.load(std::memory_order_relaxed) || status == 2) return false;
    if (status != 0) {
        *error = "llama.cpp rejected an inference batch (status " + std::to_string(status) + ").";
        return false;
    }
    return true;
}

std::string model_metadata_value(const llama_model * model, const char * key) {
    std::vector<char> buffer(4096, '\0');
    const int32_t length = llama_model_meta_val_str(model, key, buffer.data(), buffer.size());
    if (length < 0 || static_cast<size_t>(length) >= buffer.size()) return {};
    return std::string(buffer.data(), static_cast<size_t>(length));
}

} // namespace

extern "C" JNIEXPORT jstring JNICALL
Java_app_fluid_ai_llama_LlamaNativeBridge_nativeVersion(JNIEnv * env, jobject) {
    ensure_backend();
    const char * version = llama_version();
    return env->NewStringUTF(version == nullptr ? "unknown" : version);
}

extern "C" JNIEXPORT jobjectArray JNICALL
Java_app_fluid_ai_llama_LlamaNativeBridge_nativeInspectModel(
    JNIEnv * env,
    jobject,
    jstring path_value
) {
    ensure_backend();
    const std::string path = utf16_to_utf8(env, path_value);
    if (path.empty()) {
        throw_java(env, "java/lang/IllegalArgumentException", "GGUF model path must not be empty.");
        return nullptr;
    }

    llama_model_params params = llama_model_default_params();
    params.vocab_only = true;
    params.check_tensors = false;
    llama_model * model = llama_model_load_from_file(path.c_str(), params);
    if (model == nullptr) {
        throw_java(
            env,
            "java/lang/IllegalArgumentException",
            "Pinned llama.cpp could not parse the GGUF architecture and tokenizer metadata."
        );
        return nullptr;
    }

    const std::string architecture = model_metadata_value(model, "general.architecture");
    const std::string tokenizer = model_metadata_value(model, "tokenizer.ggml.model");
    llama_model_free(model);

    if (architecture.empty()) {
        throw_java(
            env,
            "java/lang/IllegalArgumentException",
            "GGUF metadata is missing general.architecture."
        );
        return nullptr;
    }

    jclass string_class = env->FindClass("java/lang/String");
    if (string_class == nullptr) return nullptr;
    jobjectArray result = env->NewObjectArray(2, string_class, nullptr);
    if (result == nullptr) {
        env->DeleteLocalRef(string_class);
        return nullptr;
    }
    jstring architecture_value = env->NewStringUTF(architecture.c_str());
    jstring tokenizer_value = env->NewStringUTF(tokenizer.c_str());
    env->SetObjectArrayElement(result, 0, architecture_value);
    env->SetObjectArrayElement(result, 1, tokenizer_value);
    env->DeleteLocalRef(architecture_value);
    env->DeleteLocalRef(tokenizer_value);
    env->DeleteLocalRef(string_class);
    return result;
}

extern "C" JNIEXPORT void JNICALL
Java_app_fluid_ai_llama_LlamaNativeBridge_nativeBeginLoad(
    JNIEnv * env,
    jobject,
    jstring load_id_value
) {
    const std::string load_id = utf16_to_utf8(env, load_id_value);
    if (load_id.empty()) {
        throw_java(env, "java/lang/IllegalArgumentException", "Load ID must not be empty.");
        return;
    }
    std::lock_guard<std::mutex> guard(g_registry_mutex);
    if (g_loads.find(load_id) != g_loads.end()) {
        throw_java(env, "java/lang/IllegalStateException", "Load ID is already registered.");
        return;
    }
    g_loads.emplace(load_id, std::make_shared<CancellationControl>());
}

extern "C" JNIEXPORT void JNICALL
Java_app_fluid_ai_llama_LlamaNativeBridge_nativeCancelLoad(
    JNIEnv * env,
    jobject,
    jstring load_id_value
) {
    const std::string load_id = utf16_to_utf8(env, load_id_value);
    auto control = find_control(g_loads, load_id);
    if (control != nullptr) control->cancelled.store(true, std::memory_order_relaxed);
}

extern "C" JNIEXPORT jlong JNICALL
Java_app_fluid_ai_llama_LlamaNativeBridge_nativeLoadModel(
    JNIEnv * env,
    jobject,
    jstring path_value,
    jstring load_id_value,
    jint context_tokens,
    jint thread_count
) {
    ensure_backend();
    const std::string path = utf16_to_utf8(env, path_value);
    const std::string load_id = utf16_to_utf8(env, load_id_value);
    if (path.empty() || load_id.empty() || context_tokens <= 0) {
        throw_java(env, "java/lang/IllegalArgumentException", "Invalid native model load arguments.");
        return 0;
    }
    auto cancellation = find_control(g_loads, load_id);
    if (cancellation == nullptr) {
        throw_java(env, "java/lang/IllegalStateException", "Native load was not registered before dispatch.");
        return 0;
    }

    llama_model_params model_params = llama_model_default_params();
    model_params.n_gpu_layers = 0; // Explicit CPU-only adapter; no accelerator fallback is implied.
    model_params.vocab_only = false;
    model_params.progress_callback = load_progress_callback;
    model_params.progress_callback_user_data = cancellation.get();

    llama_model * model = llama_model_load_from_file(path.c_str(), model_params);
    {
        std::lock_guard<std::mutex> guard(g_registry_mutex);
        g_loads.erase(load_id);
    }

    if (cancellation->cancelled.load(std::memory_order_relaxed)) {
        if (model != nullptr) llama_model_free(model);
        throw_java(env, "java/util/concurrent/CancellationException", "llama.cpp model loading was cancelled.");
        return 0;
    }
    if (model == nullptr) {
        throw_java(env, "java/lang/IllegalStateException", "llama.cpp could not load the verified GGUF weights.");
        return 0;
    }

    llama_context_params context_params = llama_context_default_params();
    const uint32_t context_size = static_cast<uint32_t>(context_tokens);
    const uint32_t batch_size = std::min<uint32_t>(context_size, 512);
    context_params.n_ctx = context_size;
    context_params.n_batch = batch_size;
    context_params.n_ubatch = std::min<uint32_t>(batch_size, 128);
    context_params.n_seq_max = 1;
    context_params.n_threads = std::clamp<int32_t>(thread_count, 1, 8);
    context_params.n_threads_batch = std::clamp<int32_t>(thread_count, 1, 8);

    llama_context * context = llama_init_from_model(model, context_params);
    if (context == nullptr) {
        llama_model_free(model);
        throw_java(env, "java/lang/IllegalStateException", "llama.cpp could not initialize the inference context.");
        return 0;
    }

    auto loaded = std::make_shared<LoadedModel>();
    loaded->model = model;
    loaded->context = context;
    loaded->vocab = llama_model_get_vocab(model);
    loaded->context_tokens = context_size;
    loaded->batch_tokens = batch_size;

    if (cancellation->cancelled.load(std::memory_order_relaxed)) {
        throw_java(env, "java/util/concurrent/CancellationException", "llama.cpp model loading was cancelled.");
        return 0;
    }

    const jlong handle = g_next_model_handle.fetch_add(1);
    {
        std::lock_guard<std::mutex> guard(g_registry_mutex);
        g_models.emplace(handle, std::move(loaded));
    }
    return handle;
}

extern "C" JNIEXPORT void JNICALL
Java_app_fluid_ai_llama_LlamaNativeBridge_nativeBeginRequest(
    JNIEnv * env,
    jobject,
    jstring request_id_value
) {
    const std::string request_id = utf16_to_utf8(env, request_id_value);
    if (request_id.empty()) {
        throw_java(env, "java/lang/IllegalArgumentException", "Request ID must not be empty.");
        return;
    }
    std::lock_guard<std::mutex> guard(g_registry_mutex);
    if (g_requests.find(request_id) != g_requests.end()) {
        throw_java(env, "java/lang/IllegalStateException", "Request ID is already registered.");
        return;
    }
    g_requests.emplace(request_id, std::make_shared<CancellationControl>());
}

extern "C" JNIEXPORT void JNICALL
Java_app_fluid_ai_llama_LlamaNativeBridge_nativeCancelRequest(
    JNIEnv * env,
    jobject,
    jstring request_id_value
) {
    const std::string request_id = utf16_to_utf8(env, request_id_value);
    auto control = find_control(g_requests, request_id);
    if (control != nullptr) control->cancelled.store(true, std::memory_order_relaxed);
}

extern "C" JNIEXPORT jintArray JNICALL
Java_app_fluid_ai_llama_LlamaNativeBridge_nativeGenerate(
    JNIEnv * env,
    jobject,
    jlong handle_id,
    jstring request_id_value,
    jstring prompt_value,
    jint max_output_tokens,
    jfloat temperature,
    jfloat top_p,
    jlong seed,
    jobject callback
) {
    const std::string request_id = utf16_to_utf8(env, request_id_value);
    const std::string prompt = utf16_to_utf8(env, prompt_value);
    if (request_id.empty() || prompt.empty() || max_output_tokens <= 0 || callback == nullptr) {
        throw_java(env, "java/lang/IllegalArgumentException", "Invalid inference request arguments.");
        return nullptr;
    }

    auto cancellation = find_control(g_requests, request_id);
    if (cancellation == nullptr) {
        throw_java(env, "java/lang/IllegalStateException", "Native inference request was not registered.");
        return nullptr;
    }
    auto loaded = find_model(handle_id);
    if (loaded == nullptr) {
        throw_java(env, "java/lang/IllegalStateException", "Opaque llama model handle is not loaded.");
        return nullptr;
    }

    std::unique_lock<std::mutex> model_lock(loaded->mutex);
    if (cancellation->cancelled.load(std::memory_order_relaxed)) {
        std::lock_guard<std::mutex> guard(g_registry_mutex);
        g_requests.erase(request_id);
        throw_java(env, "java/util/concurrent/CancellationException", "Inference was cancelled before execution.");
        return nullptr;
    }

    jclass callback_class = env->GetObjectClass(callback);
    if (callback_class == nullptr) return nullptr;
    jmethodID on_token = env->GetMethodID(callback_class, "onToken", "(Ljava/lang/String;)Z");
    env->DeleteLocalRef(callback_class);
    if (on_token == nullptr) {
        throw_java(env, "java/lang/IllegalStateException", "Native token callback has an incompatible method signature.");
        return nullptr;
    }

    llama_sampler_chain_params sampler_params = llama_sampler_chain_default_params();
    llama_sampler * sampler = llama_sampler_chain_init(sampler_params);
    if (sampler == nullptr) {
        throw_java(env, "java/lang/IllegalStateException", "llama.cpp sampler chain could not be created.");
        return nullptr;
    }

    if (temperature <= 0.0f) {
        llama_sampler_chain_add(sampler, llama_sampler_init_greedy());
    } else {
        llama_sampler_chain_add(sampler, llama_sampler_init_top_k(40));
        llama_sampler_chain_add(sampler, llama_sampler_init_top_p(std::clamp<float>(top_p, 0.01f, 1.0f), 1));
        llama_sampler_chain_add(sampler, llama_sampler_init_temp(std::clamp<float>(temperature, 0.01f, 2.0f)));
        llama_sampler_chain_add(sampler, llama_sampler_init_dist(static_cast<uint32_t>(seed)));
    }

    llama_batch_ext * batch = llama_batch_ext_init(loaded->context);
    if (batch == nullptr) {
        llama_sampler_free(sampler);
        throw_java(env, "java/lang/IllegalStateException", "llama.cpp inference batch could not be allocated.");
        return nullptr;
    }

    const auto cleanup = [&] {
        llama_set_abort_callback(loaded->context, nullptr, nullptr);
        llama_batch_ext_free(batch);
        llama_sampler_free(sampler);
        std::lock_guard<std::mutex> guard(g_registry_mutex);
        g_requests.erase(request_id);
    };

    llama_set_abort_callback(loaded->context, abort_callback, cancellation.get());
    llama_memory_clear(llama_get_memory(loaded->context), true);

    const int32_t required_tokens = -llama_tokenize(
        loaded->vocab,
        prompt.c_str(),
        static_cast<int32_t>(prompt.size()),
        nullptr,
        0,
        true,
        false
    );
    if (required_tokens <= 0 || required_tokens > static_cast<int32_t>(loaded->context_tokens)) {
        cleanup();
        throw_java(
            env,
            "java/lang/IllegalArgumentException",
            "Prompt tokenization failed or the prompt exceeds the loaded context capacity."
        );
        return nullptr;
    }
    std::vector<llama_token> prompt_tokens(static_cast<size_t>(required_tokens));
    const int32_t actual_tokens = llama_tokenize(
        loaded->vocab,
        prompt.c_str(),
        static_cast<int32_t>(prompt.size()),
        prompt_tokens.data(),
        required_tokens,
        true,
        false
    );
    if (actual_tokens <= 0) {
        cleanup();
        throw_java(env, "java/lang/IllegalArgumentException", "llama.cpp could not tokenize the prompt.");
        return nullptr;
    }
    prompt_tokens.resize(static_cast<size_t>(actual_tokens));

    std::string process_error;
    size_t prompt_offset = 0;
    while (prompt_offset < prompt_tokens.size()) {
        const size_t batch_count = std::min<size_t>(
            loaded->batch_tokens,
            prompt_tokens.size() - prompt_offset
        );
        const bool is_last = prompt_offset + batch_count == prompt_tokens.size();
        if (!set_batch_tokens(
            batch,
            prompt_tokens,
            prompt_offset,
            batch_count,
            static_cast<llama_pos>(prompt_offset),
            is_last
        )) {
            cleanup();
            throw_java(env, "java/lang/IllegalStateException", "llama.cpp could not populate the prompt batch.");
            return nullptr;
        }
        if (!process_batch(loaded->context, batch, cancellation, &process_error)) {
            cleanup();
            if (cancellation->cancelled.load(std::memory_order_relaxed)) {
                throw_java(env, "java/util/concurrent/CancellationException", "Inference was cancelled during prompt processing.");
            } else {
                throw_java(env, "java/lang/IllegalStateException", process_error);
            }
            return nullptr;
        }
        prompt_offset += batch_count;
    }

    int32_t generated_tokens = 0;
    int32_t finish_code = 1; // output limit unless EOS/stop is observed.
    std::string pending_utf8;

    for (int32_t generated = 0; generated < max_output_tokens; ++generated) {
        if (cancellation->cancelled.load(std::memory_order_relaxed)) {
            cleanup();
            throw_java(env, "java/util/concurrent/CancellationException", "Inference was cancelled.");
            return nullptr;
        }

        const llama_token token = llama_sampler_sample(sampler, loaded->context, -1);
        if (token == LLAMA_TOKEN_NULL) {
            cleanup();
            throw_java(env, "java/lang/IllegalStateException", "llama.cpp sampler returned an invalid token.");
            return nullptr;
        }
        if (llama_vocab_is_eog(loaded->vocab, token)) {
            finish_code = 0;
            break;
        }

        std::vector<char> piece_buffer(256, '\0');
        int32_t piece_size = llama_token_to_piece(
            loaded->vocab,
            token,
            piece_buffer.data(),
            static_cast<int32_t>(piece_buffer.size()),
            0,
            false
        );
        if (piece_size < 0) {
            const int32_t required = -piece_size;
            if (required <= 0 || required > 16384) {
                cleanup();
                throw_java(env, "java/lang/IllegalStateException", "llama.cpp returned an invalid token-piece size.");
                return nullptr;
            }
            piece_buffer.assign(static_cast<size_t>(required), '\0');
            piece_size = llama_token_to_piece(
                loaded->vocab,
                token,
                piece_buffer.data(),
                required,
                0,
                false
            );
        }
        if (piece_size < 0) {
            cleanup();
            throw_java(env, "java/lang/IllegalStateException", "llama.cpp could not decode the sampled token.");
            return nullptr;
        }

        ++generated_tokens;
        pending_utf8.append(piece_buffer.data(), static_cast<size_t>(piece_size));
        std::vector<uint16_t> utf16;
        size_t consumed = 0;
        append_complete_utf8(pending_utf8, &utf16, &consumed);
        if (consumed > 0) pending_utf8.erase(0, consumed);

        if (!utf16.empty()) {
            jstring piece = utf8_to_jstring(env, utf16);
            if (piece == nullptr) {
                cleanup();
                return nullptr;
            }
            const jboolean keep_going = env->CallBooleanMethod(callback, on_token, piece);
            env->DeleteLocalRef(piece);
            if (env->ExceptionCheck()) {
                cleanup();
                return nullptr;
            }
            if (keep_going == JNI_FALSE) {
                finish_code = 2;
                break;
            }
        }

        if (generated + 1 < max_output_tokens) {
            llama_batch_ext_clear(batch);
            const int32_t index = llama_batch_ext_add_token(batch, 0, token);
            const llama_pos position = static_cast<llama_pos>(prompt_tokens.size() + generated);
            if (index < 0 || !llama_batch_ext_set_pos(batch, index, &position) ||
                !llama_batch_ext_set_output_logits(batch, index, true)) {
                cleanup();
                throw_java(env, "java/lang/IllegalStateException", "llama.cpp could not prepare the next-token batch.");
                return nullptr;
            }
            if (!process_batch(loaded->context, batch, cancellation, &process_error)) {
                cleanup();
                if (cancellation->cancelled.load(std::memory_order_relaxed)) {
                    throw_java(env, "java/util/concurrent/CancellationException", "Inference was cancelled during decoding.");
                } else {
                    throw_java(env, "java/lang/IllegalStateException", process_error);
                }
                return nullptr;
            }
        }
    }

    if (!pending_utf8.empty() && finish_code != 2) {
        std::vector<uint16_t> utf16;
        size_t consumed = 0;
        append_complete_utf8(pending_utf8, &utf16, &consumed);
        if (consumed < pending_utf8.size()) utf16.push_back(0xFFFD);
        if (!utf16.empty()) {
            jstring piece = utf8_to_jstring(env, utf16);
            if (piece != nullptr) {
                env->CallBooleanMethod(callback, on_token, piece);
                env->DeleteLocalRef(piece);
            }
        }
    }

    cleanup();
    if (env->ExceptionCheck()) return nullptr;

    jint values[3] = {
        static_cast<jint>(finish_code),
        static_cast<jint>(prompt_tokens.size()),
        static_cast<jint>(generated_tokens),
    };
    jintArray result = env->NewIntArray(3);
    if (result != nullptr) env->SetIntArrayRegion(result, 0, 3, values);
    return result;
}

extern "C" JNIEXPORT void JNICALL
Java_app_fluid_ai_llama_LlamaNativeBridge_nativeUnloadModel(
    JNIEnv * env,
    jobject,
    jlong handle_id
) {
    std::shared_ptr<LoadedModel> loaded;
    {
        std::lock_guard<std::mutex> guard(g_registry_mutex);
        auto found = g_models.find(handle_id);
        if (found == g_models.end()) {
            throw_java(env, "java/lang/IllegalStateException", "Opaque llama model handle is not loaded.");
            return;
        }
        loaded = found->second;
    }

    // A generation owns the same handle and holds this mutex until its native work exits.
    // Removing the registry entry only after acquiring the lock prevents free/use races.
    std::unique_lock<std::mutex> model_lock(loaded->mutex);
    {
        std::lock_guard<std::mutex> guard(g_registry_mutex);
        auto found = g_models.find(handle_id);
        if (found != g_models.end() && found->second == loaded) {
            g_models.erase(found);
        }
    }
    model_lock.unlock();
}
