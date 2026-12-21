# libxposed loads this entry by the name in META-INF/xposed/java_init.list.
-keep class com.daxiaamu.bambumonitor.WirelessSettingsModule {
    public <init>();
    public void onPackageReady(...);
}

# Paho uses Class.forName() and ServiceLoader for these implementations.
-keep class org.eclipse.paho.client.mqttv3.logging.JSR47Logger { public <init>(); }
-keep class org.eclipse.paho.client.mqttv3.internal.ResourceBundleCatalog { public <init>(); }
-keep interface org.eclipse.paho.client.mqttv3.spi.NetworkModuleFactory
-keep class * implements org.eclipse.paho.client.mqttv3.spi.NetworkModuleFactory {
    public <init>();
}
