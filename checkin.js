"auto";

// 在 AutoX.js 中设置每日定时运行。运行时手机需已解锁，微信需保持登录。
auto.waitFor();

var WECHAT_PACKAGE = "com.tencent.mm";
var PAGE_STATES = ["打卡成功", "今日已打卡", "立即打卡", "无需打卡", "暂不可打卡", "获取不到定位"];

function hasText(label) {
  return text(label).exists();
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
  app.launchPackage(WECHAT_PACKAGE);
  sleep(2000);

  if (waitForAny(PAGE_STATES, 2000)) return;
  if (!hasText("服务大厅")) {
    // 微信可能停在上次打开的小程序内，先返回主界面。
    for (var i = 0; i < 6 && !hasText("发现"); i++) {
      back();
      sleep(700);
    }
    if (!hasText("发现")) throw new Error("未找到微信主界面的“发现”入口");
    tapText("发现", 3000);
    tapText("小程序", 6000);
    tapText("智慧学工", 8000);
  }

  tapText("服务大厅", 12000);
  tapText("平安打卡", 10000);
}

try {
  openCheckinPage();
  var state = waitForAny(PAGE_STATES, 20000);
  if (state === "打卡成功" || state === "今日已打卡" || state === "无需打卡") {
    console.log(state);
  } else if (state === "立即打卡") {
    tapText("立即打卡", 3000);
    var result = waitForAny(["打卡成功", "今日已打卡", "获取不到定位"], 25000);
    if (result === "打卡成功" || result === "今日已打卡") {
      console.log("平安打卡成功");
    } else if (result === "获取不到定位") {
      throw new Error("获取不到定位，请检查微信定位权限和手机定位开关");
    } else {
      throw new Error("未看到“打卡成功”，请检查微信页面和打卡记录");
    }
  } else {
    throw new Error(state || "未加载出平安打卡页面");
  }
} catch (error) {
  console.error("平安打卡失败：" + error.message);
  toast("平安打卡失败，请查看 AutoX.js 日志");
  throw error;
}
