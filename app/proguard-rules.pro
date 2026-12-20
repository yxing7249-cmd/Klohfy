# Shizuku user service is instantiated by class name from another process.
-keep class com.mohnish.island.ShellService { *; }
-keep class com.mohnish.island.IShellService { *; }
-keep class com.mohnish.island.IShellService$* { *; }
