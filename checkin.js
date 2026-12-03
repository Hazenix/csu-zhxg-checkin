"auto";

// 需在 AutoX.js 中手动创建每天 21:00 的定时任务；锁屏时等待解锁，失败后当晚重试。

var WECHAT_PACKAGE = "com.tencent.mm";
var CHECKIN_HOUR = 21;
var LOCK_CHECK_INTERVAL_MS = 15 * 1000;
var RETRY_INTERVAL_MS = 5 * 60 * 1000;
var PAGE_STATES = ["打卡成功", "今日已打卡", "立即打卡", "无需打卡", "暂不可打卡", "获取不到定位"];
var checkinStorage = storages.create("csu-zhxg-checkin");

function hasText(label) {
  return text(label).exists();
}

function isWechatMain() {
  return hasText("发现") && hasText("通讯录");
}

function waitForAny(labels, timeoutMs) {
  var deadline = Date.now() + timeoutMs;
  while (Date.now() < deadline) {
    for (var i = 0; i < labels.length; i++) {
      if (hasText(labels[i])) return labels[i];
    }
    sleep(500);
  }
  return null;
}

function tapText(label, timeoutMs) {
  if (currentPackage() !== WECHAT_PACKAGE) throw new Error("微信界面被切走");
  var node = text(label).findOne(timeoutMs);
  if (!node) throw new Error("找不到“" + label + "”");

  // H5 的文字节点通常不可点击，先找可点击的父节点，再退回到屏幕坐标。
  var target = node;
  for (var i = 0; i < 4 && target; i++) {
    if (target.clickable() && target.click()) return;
    target = target.parent();
  }
  var bounds = node.bounds();
  if (!click(bounds.centerX(), bounds.centerY())) {
    throw new Error("点击“" + label + "”失败");
  }
}

function openCheckinPage() {
  if (!app.launchPackage(WECHAT_PACKAGE)) throw new Error("无法打开微信");
  sleep(2000);

  // 必须重新进入页面，避免把昨天留在屏幕上的“打卡成功”误当成今天的结果。
  for (var i = 0; i < 8 && !isWechatMain(); i++) {
    back();
    sleep(700);
  }
  if (!isWechatMain()) throw new Error("未找到微信主界面");

  tapText("发现", 3000);
  tapText("小程序", 6000);
  tapText("智慧学工", 8000);
  tapText("服务大厅", 12000);
  tapText("平安打卡", 10000);
}

function checkinOnce() {
  openCheckinPage();
  var state = waitForAny(PAGE_STATES, 20000);
  if (state === "打卡成功" || state === "今日已打卡" || state === "无需打卡") {
    return state;
  } else if (state === "立即打卡") {
    tapText("立即打卡", 3000);
    var result = waitForAny(["打卡成功", "今日已打卡", "获取不到定位"], 25000);
    if (result === "打卡成功" || result === "今日已打卡") {
      return result;
    } else if (result === "获取不到定位") {
      throw new Error("获取不到定位，请检查微信定位权限和手机定位开关");
    } else {
      throw new Error("未看到“打卡成功”，请检查微信页面和打卡记录");
    }
  } else {
    throw new Error(state || "未加载出平安打卡页面");
  }
}

var now = new Date();
var today = now.toDateString();
var midnight = new Date(now.getFullYear(), now.getMonth(), now.getDate() + 1).getTime();
if (now.getHours() < CHECKIN_HOUR || checkinStorage.get("lastDoneDay") === today) {
  console.log("当前不需要打卡");
  exit();
}

auto.waitFor();
var keyguard = context.getSystemService("keyguard");
if (!keyguard) throw new Error("无法检查手机锁屏状态");

function pauseBeforeMidnight(intervalMs) {
  var remainingMs = midnight - Date.now();
  if (remainingMs > 0) sleep(Math.min(intervalMs, remainingMs));
}

while (Date.now() < midnight) {
  if (checkinStorage.get("lastDoneDay") === today) break;
  if (keyguard.isKeyguardLocked()) {
    pauseBeforeMidnight(LOCK_CHECK_INTERVAL_MS);
    continue;
  }

  var previousPackage = currentPackage();
  try {
    var result = checkinOnce();
    if (new Date().toDateString() !== today) throw new Error("打卡跨过午夜，请人工核对结果");
    checkinStorage.put("lastDoneDay", today);
    console.log("平安打卡已完成：" + result);
    break;
  } catch (error) {
    console.error("平安打卡未完成：" + error.message + "；稍后重试");
  } finally {
    if (previousPackage && previousPackage !== WECHAT_PACKAGE && currentPackage() === WECHAT_PACKAGE) {
      try { app.launchPackage(previousPackage); } catch (ignored) {}
    }
  }
  pauseBeforeMidnight(RETRY_INTERVAL_MS);
}

if (checkinStorage.get("lastDoneDay") !== today) {
  console.error("今天未完成平安打卡，请检查 AutoX.js 日志");
}
