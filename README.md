![SmsForwarderOA](pic/SmsForwarderOA.png)

# SmsForwarderOA（短信转发器OA）

> 本项目基于 [pppscn/SmsForwarder](https://github.com/pppscn/SmsForwarder) 二次开发，遵循并保留原项目 **BSD-2-Clause** 开源协议。

[English Version](README_en.md)

[![GitHub release](https://img.shields.io/github/release/RaulVan/SmsForwarderOA.svg)](https://github.com/RaulVan/SmsForwarderOA/releases)
[![GitHub stars](https://img.shields.io/github/stars/RaulVan/SmsForwarderOA)](https://github.com/RaulVan/SmsForwarderOA/stargazers)
[![GitHub issues](https://img.shields.io/github/issues/RaulVan/SmsForwarderOA)](https://github.com/RaulVan/SmsForwarderOA/issues)
[![GitHub license](https://img.shields.io/github/license/RaulVan/SmsForwarderOA)](https://github.com/RaulVan/SmsForwarderOA/blob/main/LICENSE)

---

## 项目简介

**短信转发器OA（`cn.ppps.forwarder.oa`）** 是一款面向长期后台常驻场景深度优化的 Android 消息转发与自动化工具，可在保留原版完整功能的基础上，显著降低后台常驻耗电、内存占用与消息转发延迟。

- **独立包名共存**：使用独立包名 `cn.ppps.forwarder.oa`，可与原版共存安装，互不覆盖数据。
- **零统计上报**：已彻底移除友盟统计等第三方遥测与服务端上报埋点，所有消息仅按用户配置的规则流转。

---

## 核心功能

- **多来源监听**：短信 / 彩信、来电 / 去电 / 未接通话、指定 APP 通知（支持关键词黑名单、自动消除通知、仅锁屏转发）。
- **灵活规则引擎**：支持手机号 / 包名 / UID / 正文 / 正则 / 多重逻辑（`&&` / `||`）匹配、SIM 卡槽过滤、正则替换、免打扰时段与 30 个模板变量。
- **16 种发送通道**：Webhook、企业微信（群机器人 / 应用）、钉钉（群机器人 / 企业内机器人）、飞书（群机器人 / 企业应用）、邮箱（支持 S/MIME 与 PGP）、Bark、Telegram、Server酱、PushPlus、Gotify、短信、URL Scheme、Socket（TCP / UDP / MQTT）。
- **自动任务与主动控制**：支持 12 种触发条件（定时 Cron、地理围栏、网络、电量、充电、锁屏、蓝牙、SIM 卡等）与 12 种执行动作；内置 HTTP 服务端 / 客户端远程查询与控制、短信指令（`smsf#`）及 Frp 内网穿透。

---

## OA 版主要优化

1. **极速内存直通转发流水线**：
   - 构建 `RuleAndTaskCache` 内存热缓存（Room `InvalidationTracker` 实时同步、预编译正则与语法树、消除 N+1 查询）；
   - 引入 `FastForwardPipeline` 与全局 `ForwardHttpInterceptor`，合并单次转发日志写入并 100% 复用全局 OkHttp 连接池，噪音通知 0 磁盘写入、0 WorkManager 唤醒。
2. **后台极致低功耗改造**：
   - 移除 1Hz 定时写盘保活循环，按启用中的自动任务通过 `DynamicReceiverManager` 动态订阅/注销电量、锁屏、网络、蓝牙系统广播（无自动任务时保持 0 广播唤醒）；
   - 模板电池/网络变量改为按需内核粘性读取 + TTL 内存缓存；
   - 懒加载闪光灯/振动服务（消除常驻 `CameraManager` 硬件线程），退后台自动挂起列表 Paging 查询并支持返回键释放 UI/GPU 线程；
   - 无地理围栏任务时定位服务自动降级为 `PASSIVE_PROVIDER` 被动低功耗监听。
3. **存储与兼容性升级**：
   - Room 数据库升级至 `v22`，开启 `WAL` 日志模式并补充 6 组高频查询复合索引；日志落盘改为按需异步批量队列；
   - 升级 `org.conscrypt:conscrypt-android:2.5.3` 并启用 `jniLibs.useLegacyPackaging = true`，全架构 `.so` 均满足 Android 15/16/17 **16KB 页大小对齐**（`LOAD Align = 0x4000`）。

---

## 工作流程

![工作流程](pic/working_principle.png "working_principle.png")

---

## 本地编译与签名

- **环境要求**：JDK 17、Android SDK（`compileSdk 33`）。
- **签名配置**：在项目根目录创建 `keystore/keystore.properties`（已被 `.gitignore` 忽略，切勿提交私钥）：
  ```properties
  storeFile=../keystore/your_release.jks
  storePassword=your_store_password
  keyAlias=your_key_alias
  keyPassword=your_key_password
  ```
- **构建命令**：
  ```bash
  export JAVA_HOME=$(/usr/libexec/java_home -v 17)
  sh ./gradlew testDebugUnitTest assembleDebug
  # 构建 Release 安装包
  sh ./gradlew assembleRelease
  ```

---

## 隐私与免责声明

- 本项目为开源工具，**不包含任何友盟或第三方数据统计上报代码**；除您主动配置的转发目标及手动触发的检查更新外，不向外部发送任何数据。
- 请仅将本项目用于合法合规的个人设备管理或企业内部 OA 消息流转场景，使用者须自行承担因使用或分发本软件产生的全部责任。

---

## 致谢

本项目基于并感谢以下优秀开源项目（完整第三方许可清单亦内置于应用“关于软件 → 开源许可”）：

- [pppscn/SmsForwarder](https://github.com/pppscn/SmsForwarder)（上游开源项目，BSD-2-Clause）
- [xiaoyuanhost/TranspondSms](https://github.com/xiaoyuanhost/TranspondSms)
- [xuexiangjys/XUI](https://github.com/xuexiangjys/XUI) / [XUpdate](https://github.com/xuexiangjys/XUpdate)
- [getActivity/XXPermissions](https://github.com/getActivity/XXPermissions) / [MultiLanguages](https://github.com/getActivity/MultiLanguages)
- [yanzhenjie/AndServer](https://github.com/yanzhenjie/AndServer) / [fatedier/frp](https://github.com/fatedier/frp) / [gyf-dev/Cactus](https://github.com/gyf-dev/Cactus) / [google/conscrypt](https://github.com/google/conscrypt)

---

## LICENSE

本项目遵循 [BSD 2-Clause License](LICENSE)。
