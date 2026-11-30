import { secrets, SourceError, type PageEvent, type PageResult, type PageSpec } from "@plugscape/sdk";

const LOGIN_KEY = "demoLogin";
const CHALLENGE = "demo-captcha";
const ANSWER = "2468";

// 固定验证码随插件脚本打包，可以离线调试宿主的验证码页与登录回调。
const CAPTCHA_IMAGE =
  "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAHQAAAAoAgMAAABSuDY4AAAADFBMVEXo7/kcLEmXpbwAAAD5WoNbAAAAuElEQVR4" +
  "2u2SwQ2DMAxFHVRvUJbIFOHQeyolCHWDdoos0R2Ip+x3qCJCy7W9YMmR4ZmfbwuiI34YfcDBDonCRNfSGLXFLQVH" +
  "30ATlGhq0Q+q1M2VelWFoPEndFGgTubV15XqDTQ2rFBzQV4hyvdpaxovtQOuJG89U3zT8JTPiQwEz6D5hoOHdiJi" +
  "PHt+SDGvnttryyIC7VCysk9HScvMAeaXXdWwOapN/rZnK8lUqvbWE9l0/MD/jhf6synM1iEB4AAAAABJRU5ErkJg" +
  "gg==";

export async function isDemoSignedIn(): Promise<boolean> {
  return Boolean(await secrets.get(LOGIN_KEY));
}

export function loginPage(signedIn = false, status?: string): PageSpec {
  if (signedIn) {
    return {
      id: "login",
      type: "message",
      title: "示例登录",
      status: "已通过示例登录验证",
      actions: [{ id: "sign-out", label: "退出示例登录", style: "secondary" }],
    };
  }
  return {
    id: "login",
    type: "captcha",
    title: "填写示例验证码",
    description: "填写图中的四位数字。登录后可搜索「登录测试」验证结果。",
    status,
    imageUrl: CAPTCHA_IMAGE,
    fields: [{ key: "code", label: "验证码", type: "text", required: true }],
    actions: [{ id: "verify", label: "验证", style: "primary" }],
    state: { challenge: CHALLENGE },
  };
}

export async function handleLoginEvent(event: PageEvent): Promise<PageResult> {
  switch (event.actionId) {
    case "verify":
      // 宿主把页面 state 和用户输入一起传回。验证成功后用 secrets 跨会话保存状态。
      if (event.state.challenge !== CHALLENGE || event.values.code?.trim() !== ANSWER) {
        return { type: "update", page: loginPage(false, "验证码不匹配，请重试") };
      }
      await secrets.set(LOGIN_KEY, "verified");
      return { type: "close", result: { authenticated: "true" } };
    case "sign-out":
      await secrets.delete(LOGIN_KEY);
      return { type: "update", page: loginPage() };
    default:
      throw new SourceError("NOT_FOUND", `找不到页面操作 ${event.actionId}`);
  }
}
