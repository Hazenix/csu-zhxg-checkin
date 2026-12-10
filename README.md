# CSU 智慧学工平安打卡

安卓应用，每天 21:00 在后台向中南大学智慧学工接口提交“平安打卡”。执行时不打开微信、不点击屏幕，手机锁屏或正在使用都不会被切走；Android 会短暂显示定位任务通知。

正式版 `1.0.0` 已收到真实手机手动后台打卡成功反馈。每天 21:00 自动执行、跨日登录态续期和不同手机厂商的后台限制仍需持续验证；请以学校当天打卡记录为准。

## 手机上怎么设置

1. 安装 Release 中的 `csu-zhxg-checkin-v1.0.0.apk`，打开“智慧学工打卡”。已安装 beta.5 的手机通常可直接覆盖升级，模拟器已验证该升级路径。从 beta.2 升级时，旧的屏幕点击定时任务会自动关闭，需要重新开启后台任务。
2. 选择登录方式：
   - **方式 1：学校登录页。** 在应用内打开 CSU 统一身份认证页，手动登录一次。应用保存业务会话和校园会话；会话过期且无法自动续期时，通知你重新登录。
   - **方式 2：账号密码自动续期。** 自愿输入学号和统一身份认证密码，点击“保存账号密码并开启自动续期”，再点“验证账号密码能否在后台登录”。凭据用 Android Keystore 加密保存在本机。若学校要求验证码、短信或二次验证，后台登录会停止并提示手动登录。
3. 点“授权位置”：先在系统弹窗选择**精确**和**使用时允许**，再点一次“授权位置”，按页面指引在系统设置中选择**始终允许**。后台打卡只使用手机当时取得的真实位置。
4. 点“允许闹钟和提醒”和“允许通知”，在 Android 设置里完成授权。返回应用后，页面状态会更新。
5. 点“开启每天 21:00 后台打卡”。可以点“现在用后台请求测试打卡”检查真实请求；这个按钮会尝试当天实际打卡，但失败后**不会**开启额外的五分钟循环。

Android 不允许应用代用户授予定位、精确闹钟和通知权限，所以首次安装仍需完成这些系统弹窗。使用方式 2 时，建议先用“验证账号密码能否在后台登录”，再开启定时任务。

## 打卡逻辑

每天 21:00，应用启动短时前台定位服务，取新鲜的设备位置并转换为学校 H5 使用的 GCJ-02 坐标。若业务 JWT 过期，先尝试用校园登录会话获取当天 token；启用方式 2 后，会话失效时再按学校登录表单重新认证。随后查询当天打卡批次与状态，未打卡才加密提交，并再次查询学校记录确认成功。

网络或定位暂时失败时，当天每五分钟在后台重试，午夜停止。账号需要验证码、权限失效或学校明确返回不可打卡时，停止当天重试并显示原因。页面会实时显示定位、登录、查询、提交和确认进度；定位最多等待 10 秒，任务超过两分钟无结果会显示超时提示。通知权限允许时也会显示结果通知。

学校登录、接口、打卡规则可能调整。真实手机的手动后台打卡已得到成功反馈；无人值守的跨日执行仍未验证，不能保证每天一定成功。学校如果强制每次都进行验证码或二次验证，方式 2 也无法自动完成那一步。

## 隐私与安全

- 账号、密码、JWT、CAS Cookie 和加密随机值不会写入源码、构建产物中的常量或 Git 仓库。
- 本机保存的登录材料使用 Android Keystore 的 AES-GCM 加密，卸载应用后清除。应用不读取学校登录页中的密码字段。
- 正常运行只向 `ca.csu.edu.cn` 和 `zhxg.csu.edu.cn` 发请求；不需要 Whistle 代理，不使用第三方逆地理编码服务。服务器允许空地址时会提交坐标和空地址，保持 H5 页面获取不到地址时的行为。
- 关闭自动续期可点“清除本机保存的账号密码”；关闭定时任务可点“关闭定时打卡”。

## 构建与验证

需要 Android SDK 37、JDK 17 或更新版本。开发构建：

```sh
ANDROID_HOME="$HOME/Library/Android/sdk" ./gradlew testDebugUnitTest assembleDebug
```

开发 APK 位于 `app/build/outputs/apk/debug/app-debug.apk`。正式包由维护者执行以下命令构建，签名配置按 `release-signing.env.example` 保存在本机，密钥与密码不进入 Git：

```sh
ANDROID_HOME="$HOME/Library/Android/sdk" scripts/build-release.sh
```

正式 APK 位于 `dist/csu-zhxg-checkin-v1.0.0.apk`。发布签名使用 Android 签名迁移记录：Android 9 及以上验证新的正式证书；Android 8 为兼容已安装的 beta，继续验证旧测试证书。维护者必须妥善备份本机正式签名密钥和迁移记录，否则将无法发布可覆盖安装的更新。

已验证：DES/ECB/PKCS7 加密测试向量、21:00 闹钟时间计算、正式版构建与签名、Android `lintVitalRelease`、Android 模拟器中 H5 学校登录页加载及位置权限引导、beta.5 覆盖升级到 1.0.0。用户反馈真实手机手动后台打卡正常。尚未验证：跨日登录态自动续期、不同安卓厂商的后台限制、锁屏后次日 21:00 执行。

## 电脑端（Windows / Python）使用

仓库在 [`pc/csu_checkin.py`](pc/csu_checkin.py) 提供了桌面端命令行工具，复用相同的 CAS 认证、DES/ECB 加密和智慧学工接口逻辑；本机凭据使用 Windows DPAPI 加密保存在 `%LOCALAPPDATA%\csu-zhxg-checkin\`，不进入 Git 仓库。

安装依赖（需 Python 3.10+）：

```powershell
pip install -r pc/requirements.txt
```

常用命令：

```powershell
# 1. 保存学号密码并验证后台登录（若学校要求验证码，可改用 browser-login）
python pc/csu_checkin.py login --username 你的学号
python pc/csu_checkin.py browser-login

# 2. 设置默认打卡坐标（GCJ-02；若输入 GPS/WGS84 坐标可加 --wgs84）
python pc/csu_checkin.py set-location --lng 经度 --lat 纬度

# 3. 查看状态 / 立即打卡
python pc/csu_checkin.py status
python pc/csu_checkin.py checkin

# 4. 开启 / 关闭 Windows 每天定时打卡（支持随机时间窗口，如 20:30-21:00）
python pc/csu_checkin.py schedule --time 20:30 --jitter-minutes 30
python pc/csu_checkin.py unschedule
```
