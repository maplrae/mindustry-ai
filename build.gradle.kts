import java.time.OffsetDateTime

plugins{
    java
}

group = "mindustryai"

// 版本号来源优先级：-PmodVersion=0.2.0 > gradle.properties 里的 modVersion。
// jar 文件名会带上版本号，并在 dist/ 留一份存档，方便回退测试。
val modVersion = (findProperty("modVersion") as String?) ?: "0.4.23"
version = modVersion

// 目标版本：v8 build 160.8（桌面端）
val mindustryVersion = "v160.8"

repositories{
    mavenCentral()

    // 直接从 Mindustry 的 GitHub Release 下载编译依赖，不需要额外仓库。
    ivy{
        url = uri("https://github.com/")
        patternLayout{
            artifact("/[organisation]/[module]/releases/download/[revision]/dependencies.jar")
        }
        metadataSources{ artifact() }

        content{
            includeVersion("Anuken", "Mindustry", mindustryVersion)
        }
    }
}

// 本机已经把 dependencies.jar 下到 .tools 时直接用；否则回退到 GitHub Release。
// 这样可以绕开部分 JDK 不信任本机证书链的问题。
val localDependencies = file(".tools/deps/dependencies-v160.8.jar")

dependencies{
    if(localDependencies.exists()){
        compileOnly(files(localDependencies))
    }else{
        compileOnly("Anuken:Mindustry:$mindustryVersion")
    }
}

java{
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

tasks.withType<JavaCompile>().configureEach{
    options.release.set(17)
    options.encoding = "UTF-8"
}

sourceSets.main{
    java.setSrcDirs(listOf("src"))
}

// 生成带当前版本号的 mod.hjson，避免手工改版本时漏掉。
val generateModHjson = tasks.register("generateModHjson"){
    val template = file("mod.hjson")
    val outputDir = layout.buildDirectory.dir("generated/mod")
    val currentVersion = modVersion

    inputs.file(template)
    inputs.property("modVersion", currentVersion)
    outputs.dir(outputDir)

    doLast{
        val out = outputDir.get().file("mod.hjson").asFile
        out.parentFile.mkdirs()
        out.writeText(
            template.readText(Charsets.UTF_8).replace(
                Regex("(?m)^version:\\s*\".*\"\\s*$"),
                "version: \"$currentVersion\""
            ),
            Charsets.UTF_8
        )
    }
}

// 生成运行时版本信息，HUD 和日志里可以直接看到实际加载的版本。
val generateVersionInfo = tasks.register("generateVersionInfo"){
    val outputDir = layout.buildDirectory.dir("generated/version")
    val currentVersion = modVersion

    inputs.property("modVersion", currentVersion)
    outputs.dir(outputDir)

    doLast{
        val out = outputDir.get().file("mindustryai-version.properties").asFile
        out.parentFile.mkdirs()
        out.writeText(
            "version=$currentVersion\nbuildTime=${OffsetDateTime.now()}\n",
            Charsets.UTF_8
        )
    }
}

tasks.jar{
    dependsOn(generateModHjson, generateVersionInfo)
    archiveFileName.set("mindustry-ai-$modVersion-desktop.jar")

    from(layout.buildDirectory.dir("generated/mod")){
        include("mod.hjson")
    }

    from(layout.buildDirectory.dir("generated/version")){
        include("mindustryai-version.properties")
    }

    from(projectDir){
        include("icon.png")
    }

    from("assets/"){
        include("**")
    }

    // 每次正式构建都往 dist/ 放一份带版本号的 jar，方便以后对比/回退。
    doLast{
        val dist = layout.projectDirectory.dir("dist").asFile
        dist.mkdirs()
        val source = archiveFile.get().asFile
        source.copyTo(File(dist, source.name), overwrite = true)
        logger.lifecycle("Archived: dist/${source.name}")
    }
}
