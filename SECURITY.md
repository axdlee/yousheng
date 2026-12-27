# 安全策略

## 支持范围
安全修复只针对最新的 release 版本（当前为 v0.4.7）。

## 报告漏洞
请**不要**在公开 Issue 里披露漏洞细节、真实 API Key、设备序列号或内网地址。

- 首选：在本仓库的 GitHub「Security」页使用 **Report a vulnerability**（私密漏洞报告）。
- 如果不便使用 GitHub 私密报告，可开一个不含细节的 Issue，说明希望私下联系。

报告时请尽量给出：受影响版本、复现步骤、影响范围，以及（如果方便）修复建议。

## 范围
欢迎报告以下类型的问题：
- API Key / 凭据的存储与泄漏（Keystore、DataStore、日志、备份、错误提示脱敏）；
- 备份导出 / 恢复流程中的数据完整性与越权读写；
- 局域网遥控服务（`RemoteControlServer`）的鉴权、配对码、令牌、限流与请求解析；
- 权限使用越界、导出组件暴露、WebView / Intent 注入；
- 云端 LLM / 云端 TTS 客户端中的敏感信息泄漏或 SSRF 类问题。

## 已知设计（非漏洞）
- 仓库与发布包里不含任何 API Key；用户填写的 Key 用 Android Keystore 加密后存在本机 DataStore。
- 遥控服务只在局域网启动，要求配对码换取令牌；不监听公网。
- release 包目前使用 Android debug 签名（家庭自用，见 README「快速开始」）；这**不**用于对外分发。
- 应用没有账号体系、遥测或广告 SDK。
