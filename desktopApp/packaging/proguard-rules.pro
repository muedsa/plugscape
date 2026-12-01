# 这些服务由 JVM 读取 META-INF/services 后实例化。保留图像抓取、数据库和 VLC 发现的构造入口。
-keep class coil3.network.ktor3.internal.KtorNetworkFetcherServiceLoaderTarget {
    public <init>();
}
-keep class io.ktor.client.engine.java.JavaHttpEngineContainer {
    public <init>();
}
-keep class org.sqlite.JDBC {
    public <init>();
}
-keep class * implements uk.co.caprica.vlcj.factory.discovery.provider.DiscoveryDirectoryProvider {
    public <init>();
}

# SQLite 本地库直接按名称查找这些 Java 类型及其回调成员。
-keep class org.sqlite.BusyHandler { *; }
-keep class org.sqlite.Collation { *; }
-keep class org.sqlite.Function** { *; }
-keep class org.sqlite.ProgressHandler { *; }
-keep class org.sqlite.core.DB$ProgressObserver { *; }
-keep class org.sqlite.core.NativeDB { *; }
