# 屏幕作息记录 (ScreenHabitTracker)

极简、无后台常驻、不惧杀进程的 Android 开屏/息屏与 App 使用习惯记录工具。

## 工作原理
- 不监听实时广播、不挂常驻前台通知。
- 直接按需 + 定时（WorkManager 每 6 小时）从系统 `UsageStatsManager` 增量拉取开屏、息屏与 App 前后台事件，去重存入本地 SQLite 数据库。
- 首次打开自动回溯系统缓存的最近 7~10 天记录。
- 夜间睡眠估算按「前晚 20:00 ~ 当日 14:00 最长息屏区间」计算，自动忽略 45 秒以内的半夜看时间短亮屏。
- 导出 CSV 自带 UTF-8 BOM，Windows Excel 双击直接打开无乱码。

## GitHub Actions 云端打包 APK（零本地开发环境）
1. 在 GitHub 新建一个仓库（建议设为 **Private** 私有仓库）。
2. 将本压缩包解压后的全部文件上传至仓库根目录（注意必须包含 `.github/workflows/build-apk.yml`）。
3. 打开仓库顶部的 **Actions** 页面，等待约 2~3 分钟构建完成。
4. 点进构建记录，在底部 **Artifacts** 中下载 `ScreenHabitTracker-APK`，解压得到 `app-debug.apk` 安装到手机。
5. 首次打开 App，点击顶部提示栏 **去授权**，开启「使用情况访问权限」即可。
