# 从源码构建 v0.3.3

**历史适用范围：** 本页论坛成品校验工具核对旧论坛版本，不能用作第71批的身份认证；后者见 [开发状态](DEVELOPMENT_STATUS.md) 与交接包的实际制品摘要。

本版本使用 JDK 21 编译，输出 Java 17 字节码。准备 Python 3.10 或更新版本、Gradle 8.10.2（仓库带 Wrapper）和自己的 Starsector 0.98a-RC8。使用包含 `starfarer.api.jar` 的游戏核心目录。要生成论坛包里的两个势力争霸监听器，还需要包含 Nexerelin 0.12.2 系列及配套 LazyLib、MagicLib 的模组目录，其中能找到 `ExerelinCore.jar`。下面的构建命令均在源码根目录执行。

## Windows PowerShell

将路径换成自己的安装位置，并确保 `java -version` 和 `JAVA_HOME` 指向 JDK 21。

```powershell
$env:STARSECTOR_CORE = 'D:\Games\Starsector\starsector-core'
$env:STARSECTOR_MODS = 'D:\Games\Starsector\mods'
python scripts/prepare_source_build.py --game-core "$env:STARSECTOR_CORE"
.\gradlew.bat jar verifyEngineForkArtifact launcherJar
python browser-launcher/scripts/build.py
python browser-launcher/scripts/package_game_runtime.py
```

## Linux 或 macOS

```sh
export STARSECTOR_CORE="/path/to/directory-containing-starfarer.api.jar"
export STARSECTOR_MODS="/path/to/mods"
python3 scripts/prepare_source_build.py --game-core "$STARSECTOR_CORE"
./gradlew jar verifyEngineForkArtifact launcherJar
python3 browser-launcher/scripts/build.py
python3 browser-launcher/scripts/package_game_runtime.py
```

`prepare_source_build.py` 从 Maven Central 取得 FlatLaf 和 steamworks4j，再逐个核对 SHA-256。若已有论坛安装包，可在同一命令后加 `--forum-zip "/path/to/星际共航0.3.3_安装包.zip"`，从包内取得相同的两项依赖。本机游戏目录提供编译接口以及浏览器启动器所需的 JSON、Log4j。首次运行 Wrapper 还需要下载 Gradle；已经安装 Gradle 8.10.2 时可以直接调用它。

成品位于 `browser-launcher/dist/Coop-0.3.3-Game-Java.zip`。Gradle 负责核心、桌面启动器和引擎适配类，`verifyEngineForkArtifact` 对编译出的 32 个引擎 class 逐一核对发行指纹。随后两个 Python 入口构建浏览器桥、Steam 桥，并生成三端安装目录和修复用副本。

## 与论坛版本核对

论坛 0.3.3 的 ZIP SHA-256 为 `1f27d75d7f315fb72c075d2377ad7cf278cf105086fe23bf1d4b76a2eb1c4ae7`。原归档使用 `dev-uncommitted` 构建标记。需要逐字节比对 class 时，解压发布的完整源码 ZIP 到**任何 Git 工作树以外**的目录，使用 JDK 21、上面的全量依赖和命令构建。正常在 Fork 里开发时会写入本地 Git 提交标识。

```sh
python3 scripts/verify_forum_build.py "/path/to/星际共航0.3.3_安装包.zip" "browser-launcher/dist/Coop-0.3.3-Game-Java.zip"
```

该命令验证两份包的内部清单和修复副本，对五个自有 JAR 逐个比较全部 class、内置资源及运行时身份字段，并逐文件核对其余随包资源。构建时间和 ZIP/JAR 容器时间戳可导致整包 SHA-256 不同。源码构建还会把上游保留的 FlatLaf 许可随主目录和修复副本一起装入。

## 测试输入

`src/test/java`、浏览器和 Steam 的测试源码随仓库提供。原开发环境的玩家存档、日志、星区结构投影、从玩家存档导出的舰队样本，以及从游戏直接拷贝的原版图标和舰船变体不随源码分发。依赖这些输入的历史回放须使用有权使用的本地样本。本次发布核对覆盖编译和制品一致性，双人、三人或跨平台游戏验收请参照对应版本的实测记录。
