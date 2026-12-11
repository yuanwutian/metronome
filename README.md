# 节拍器

一个极简的安卓节拍器，给练琴用。Kotlin + Jetpack Compose，**无权限、无网络、无后台服务、无广告**。

<!-- 功能列表 -->
## 功能

- **BPM 30–250**：点击大数字可直接键入，`−`/`+` 点按微调、长按连发
- **拍号**：2/4、3/4、4/4、6/8，切换后自动回到首拍
- **重音**：首拍高亮异色 + 2000 Hz 高音；6/8 的第 4 个八分音符为次强拍（1500 Hz）
- **亮屏常驻**：播放时不会自动息屏

## 计时与延迟

节拍不靠 `Handler.postDelayed` 或协程 `delay()` —— 它们的抖动在 ±10–50 ms 且会累积漂移。

实际做法是用 `AudioTrack` 流式写入采样，节拍位置在采样级别计算：

- 48 kHz / 256 帧一块（约 5.3 ms），单声道 PCM 16 bit
- 缓冲区固定 8192 字节（约 43 ms），避免深缓冲带来的固定偏音
- 每秒钟用 `AudioTrack.getTimestamp()` 标定一次真实输出延迟，拍点高亮按该延迟延后推送
- 因为标定跟随实际输出通路，插上蓝牙耳机后会自动补偿更大的延迟

## 环境

| 组件 | 版本 |
|---|---|
| JDK | 21 |
| Gradle | 9.9.4 |
| AGP | 9.5.3 |
| compileSdk / targetSdk | 37 |
| minSdk | 35 |

依赖仓库优先走阿里云镜像，官方源兜底。

## 构建

```bash
gradle assembleDebug
```

产出 `app/build/outputs/apk/debug/app-debug.apk`。

release 包需要工程根目录下的 `keystore.properties` 和对应的 `.jks`。两者都在 `.gitignore` 里，**不在本仓库中**；缺少时构建会自动降级为不签名，`assembleDebug` 不受影响。

## 图标

自适应图标的前景是从 Sans Serif Collection 字体里抽取 **U+1D122**（MUSICAL SYMBOL F CLEF）的真实字形轮廓，转成 `VectorDrawable` 后生成，未使用位图。
