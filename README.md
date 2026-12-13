# ZipFind

[![build](https://github.com/27468846/ZipFind/actions/workflows/build.yml/badge.svg)](https://github.com/27468846/ZipFind/actions/workflows/build.yml)

在 Android 上**搜压缩包里的文件名**，点结果直接让 **MT 管理器**定位到那个压缩包。手机有 root 时还能搜 `Android/data`、`/data` 里的包。

当前仓库是精简版 **ZipFind Lite**：只搜压缩包内部，外加一个系统级悬浮搜索框。

## 能做什么

- 压缩包内文件名搜索：zip / apk / jar、7z、rar(RAR4/5)、tar、tar.gz / bz2 / xz
- ZIP 中文名：默认 GBK 解析，带 UTF-8 标记的自动切
- `.ko` 这种写法是**后缀精确**（`.ko.bak` 不中），`*kernel*` 走通配，`a/b` 匹配包内路径
- 点命中项 → 跳 MT 定位压缩包（`resource/folder` 格式，压缩包会选中；失败退回只开目录）
- MT 已停在同一目录时会忽略重复 intent，所以重复跳转会先 `am force-stop` 再拉起（需 root）
- 悬浮搜索框：可拖动、可拉边调大小（最小 240×220dp）、贴边不自动吸附
- 读不到的目录（`Android/data`、`/data`）用 root 读，压缩包先复制到缓存再解析

不支持：加密压缩包、嵌套压缩包。

## 下载

到 [Releases](../../releases) 拿 `ZipFindLite-*.apk`，或看 Actions 里的 `apks` artifact。

## 构建

不需要 Gradle，`aapt2 + javac + d8 + apksigner`：

```bash
./scripts/fetch-libs.sh        # 拉第三方 jar（不做进仓库）
cd ZipFindLite && ./build.sh   # -> ZipFindLite-<ver>.apk
```

两个环境变量，不设就用默认路径：

- `ANDROID_SDK`：build-tools 35.0.0 + platforms/android-34
- `JDK17`：带 `javac` / `keytool` 的 JDK 17

没有 `keystore.jks` 时会自动生成一个（密码 `zipfind123`），仅供本地/CI 自测。

## root

内部 root 调用都是**常驻 `su` 进程 + stdin**，不用 `su -c`。没 root 也能用，只是受权限保护的目录搜不到。

## 目录

```
ZipFindLite/     App 源码（Java，无第三方 UI 库）
scripts/         fetch-libs.sh
.github/         CI
```
