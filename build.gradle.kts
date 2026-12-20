// LunaChatWebhook（Velocity）から届いた LunaChat の全体チャットを、Dynmap の Web チャットに出す Paper プラグイン
plugins {
    java
}

group = "com.eastcompany"
version = "1.0-SNAPSHOT"

repositories {
    mavenCentral()
    maven { url = uri("https://repo.papermc.io/repository/maven-public/") }
    maven { url = uri("https://repo.mikeprimm.com/") }
}

dependencies {
    compileOnly("io.papermc.paper:paper-api:26.3.build.+")
    compileOnly("us.dynmap:DynmapCoreAPI:3.7-beta-6")
    // Web チャットのイベント（DynmapWebChatEvent）は Bukkit 版の API にある
    compileOnly("us.dynmap:dynmap-api:3.7-beta-6") { isTransitive = false }
}

java {
    toolchain { languageVersion.set(JavaLanguageVersion.of(25)) }
}

tasks.compileJava {
    options.encoding = "UTF-8"
}

tasks.processResources {
    filteringCharset = "UTF-8"
}

tasks.jar {
    archiveFileName.set("EastDynmapBridge.jar")
}
