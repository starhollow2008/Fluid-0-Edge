# Keep AIDL interfaces and generated stubs for reflective Binder use.
-keep class app.fluid.core.IFluidCoreService { *; }
-keep class app.fluid.core.ICoreCallback { *; }
-keep class app.fluid.core.** implements android.os.Parcelable { *; }
