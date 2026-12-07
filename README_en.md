![SmsForwarderOA](pic/SmsForwarderOA.png)

# SmsForwarderOA

> This project is a derivative work based on [pppscn/SmsForwarder](https://github.com/pppscn/SmsForwarder), licensed under the **BSD-2-Clause License**.

[中文版](README.md)

[![GitHub release](https://img.shields.io/github/release/RaulVan/SmsForwarderOA.svg)](https://github.com/RaulVan/SmsForwarderOA/releases)
[![GitHub stars](https://img.shields.io/github/stars/RaulVan/SmsForwarderOA)](https://github.com/RaulVan/SmsForwarderOA/stargazers)
[![GitHub issues](https://img.shields.io/github/issues/RaulVan/SmsForwarderOA)](https://github.com/RaulVan/SmsForwarderOA/issues)
[![GitHub license](https://img.shields.io/github/license/RaulVan/SmsForwarderOA)](https://github.com/RaulVan/SmsForwarderOA/blob/main/LICENSE)

---

## Overview

**SmsForwarderOA (`cn.ppps.forwarder.oa`)** is a high-performance, ultra-low-power Android message relay and automation app optimized for 24/7 background operation while keeping full feature compatibility with upstream.

- **Independent Package ID**: Uses `cn.ppps.forwarder.oa`, allowing clean side-by-side installation with upstream without data conflicts.
- **Zero Telemetry**: Completely removes Umeng analytics and third-party tracking SDKs; messages are transmitted strictly to user-configured endpoints.

---

## Core Features

- **Multi-Source Monitoring**: SMS / MMS, incoming/outgoing/missed calls, and app notifications (with regex keyword blacklists, auto-cancel, and lock-screen-only filtering).
- **Flexible Rule Engine**: Match by phone number, package name, UID, content, regex, or compound boolean expressions (`&&` / `||`), with SIM slot filters, regex replacement, quiet hours, and 30 template tags.
- **16 Forwarding Channels**: Webhook, WeCom (Group Bot / App), DingTalk (Group Bot / Internal Bot), Feishu (Group Bot / Enterprise App), Email (with S/MIME & PGP), Bark, Telegram, ServerChan, PushPlus, Gotify, SMS, URL Scheme, and Socket (TCP / UDP / MQTT).
- **Automation & Remote Control**: 12 trigger conditions (Cron, geofencing, network, battery, charging, lock screen, Bluetooth, SIM) and 12 actions; built-in HTTP Server/Client, SMS commands (`smsf#`), and Frp tunneling.

---

## OA Edition Optimizations

1. **In-Memory Fast Forwarding Pipeline**:
   - `RuleAndTaskCache` backed by Room `InvalidationTracker` with precompiled regex/ASTs and zero N+1 SQL queries.
   - `FastForwardPipeline` + shared `ForwardHttpInterceptor` merge HTTP trace logging into a single DB update while reusing the global OkHttp connection pool; unmatched/noise notifications trigger 0 DB writes and 0 WorkManager jobs.
2. **Ultra-Low-Power Background Architecture**:
   - Eliminates the 1Hz background disk-writing loop; `DynamicReceiverManager` dynamically subscribes/unsubscribes Battery, LockScreen, Network, and Bluetooth broadcasts based on active automation tasks (0 broadcast wakeups when no tasks are enabled).
   - Battery and network template variables use on-demand sticky intent / network interface reads with short memory TTL caches.
   - Lazy-initializes flash/vibration helpers (eliminating the permanent `CameraManager` Binder thread), suspends background list Paging queries via `flowWithLifecycle`, and releases UI/GPU threads on Back exit.
   - Downgrades `LocationService` to `PASSIVE_PROVIDER` when no geofence tasks are active.
3. **Storage & Modern Android Compatibility**:
   - Room database upgraded to `v22` with `WAL` mode and 6 composite indices; asynchronous bounded-queue batch file logging.
   - Upgrades `org.conscrypt:conscrypt-android` to `2.5.3` with `jniLibs.useLegacyPackaging = true`, achieving full **16KB page-size alignment** (`LOAD Align = 0x4000`) across all ABIs for Android 15/16/17.

---

## Workflow

![Workflow](pic/working_principle_en.png "Workflow")

---

## Building Locally

- **Requirements**: JDK 17 and Android SDK (`compileSdk 33`).
- **Signing**: Create `keystore/keystore.properties` (gitignored — never commit signing keys):
  ```properties
  storeFile=../keystore/your_release.jks
  storePassword=your_store_password
  keyAlias=your_key_alias
  keyPassword=your_key_password
  ```
- **Build Commands**:
  ```bash
  export JAVA_HOME=$(/usr/libexec/java_home -v 17)
  sh ./gradlew testDebugUnitTest assembleDebug
  # Release build
  sh ./gradlew assembleRelease
  ```

---

## Privacy & Disclaimer

- This application contains **no analytics or telemetry SDKs**. Data is only sent to endpoints explicitly configured by the user.
- Please use this software strictly in compliance with applicable laws and regulations. Provided "AS IS" without warranty of any kind per the BSD 2-Clause License.

---

## Acknowledgements

This project builds upon and thanks the following open-source projects (full in-app notice available under **About → Open Source Licenses**):

- [pppscn/SmsForwarder](https://github.com/pppscn/SmsForwarder) (Upstream project, BSD-2-Clause)
- [xiaoyuanhost/TranspondSms](https://github.com/xiaoyuanhost/TranspondSms)
- [xuexiangjys/XUI](https://github.com/xuexiangjys/XUI) / [XUpdate](https://github.com/xuexiangjys/XUpdate)
- [getActivity/XXPermissions](https://github.com/getActivity/XXPermissions) / [MultiLanguages](https://github.com/getActivity/MultiLanguages)
- [yanzhenjie/AndServer](https://github.com/yanzhenjie/AndServer) / [fatedier/frp](https://github.com/fatedier/frp) / [gyf-dev/Cactus](https://github.com/gyf-dev/Cactus) / [google/conscrypt](https://github.com/google/conscrypt)

---

## LICENSE

Licensed under the [BSD 2-Clause License](LICENSE).
