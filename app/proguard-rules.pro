# Enum constant names are persisted in profile JSON and rememberSaveable state.
# Keep that contract while allowing the enum classes and their methods to be optimized.
-keepclassmembers enum io.github.wxmyyds.coldfront.domain.CoolerDeviceType { public static ** *; }
-keepclassmembers enum io.github.wxmyyds.coldfront.domain.FanMode { public static ** *; }
-keepclassmembers enum io.github.wxmyyds.coldfront.domain.LightEffect { public static ** *; }
-keepclassmembers enum io.github.wxmyyds.coldfront.domain.ConnectionState { public static ** *; }

# AppRoute uses compiler-generated Kotlin serializers; library consumer rules apply automatically.
