# 安全策略

## 报告漏洞

请勿在公开 Issue 中披露可利用的漏洞细节。通过 GitHub 私密漏洞报告
（Security -> Report a vulnerability）提交。

## 支持版本

| 版本 | 支持 |
|---|---|
| main 分支 | 是 |
| 旧版本 | 否 |

## 已启用的自动化门禁

| 检查 | 工具 | 触发 |
|---|---|---|
| SAST + 密钥扫描 + 配置审计 | Semgrep + Trivy | push(main) / PR |
| 依赖漏洞分析 | OSV-Scanner（开源替代 CodeQL） | push(main) / PR / 每周一 03:17 |
| 依赖清单（SBOM） | CycloneDX | push(main) / PR |
| 依赖许可证合规 | license-maven-plugin + license-checker | push(main) / PR |

> 说明：本仓库为**私有仓库且未购买 GitHub Advanced Security**，GitHub 自带的
> CodeQL、Security 面板、分支保护（Branch Protection）与 Rulesets 均不可用
> （API 返回 403 / 422）。因此：
> - 语义分析改用开源 OSV-Scanner 完成；
> - 分支保护需升级 GitHub Pro/Team 后再启用，或改用本地 AGENTS.md 评审流程兜底。

## 凭据管理

- 仓库内不得出现明文凭据；本地使用 `.env`（已在 `.gitignore`），示例值放 `.env.example`。
- CI 中通过 GitHub Secrets 注入，不写入工作流文件。
