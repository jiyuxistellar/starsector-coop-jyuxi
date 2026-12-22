# 接手说明与本次变更

**安装方式：** 在已有目标仓库克隆上新建个人文档分支，把 ZIP 的内容按原相对路径复制到仓库根目录。不要把它当成可安装游戏模组，也不要把这个目录 `git init` 成新仓库。保留原 `.git/`、`README.md`、`LICENSE`、`THIRD_PARTY.md`、`docs/BUILD.md`、现有游戏源码与发行历史。这批文件对核验过的公开提交都是**新增**。主线若已变化，先用文件清单比对；遇到同名已有文件先人工合并，不能覆盖后续贡献者的工作。

```sh
git fetch project xingji-gonghang
git rev-parse project/xingji-gonghang
git status --short
# 在个人文档分支复制文档后，从仓库根运行：
python3 scripts/check_collaboration_docs.py --delivery
git status --short
```
`project` 远端来自 [贡献流程](../CONTRIBUTING.md)；仅查看主线的 `git fetch` 不合并工作树。为复现本次核验，可在已取得该快照的临时克隆中从 `93b606f49245dc9167afd8101320e4f268e8b1e8` 建个人分支，切勿在工作中的玩家安装目录操作。

## 变更清单

- 根目录：`AGENTS.md` 作导航，`CONTRIBUTING.md` 规定认领、分支、验证、向指定目标提 PR。已有论坛反馈入口仍保留。
- `.github/`：增加协作任务 Issue 和 PR 模板。没有安装 workflow、没有设置保护规则、没有更改权限。
- `docs/baseline/1.1/`：正式发布归档的 12 个文本文件原字节，包括四卷、历史/冻结记录、验收/烟测模板和原清单；未编辑。新增入口和第三方兼容**评审稿**在其外层。
- `docs/ARCHITECTURE.md` 与 `docs/status/SOURCE_MAP.tsv`：不同 Git 树上 27 组具体源码位置；新候选才有的实现不冒充公开分支已有。
- `docs/DEVELOPMENT_STATUS.md` 和 `docs/status/`：真实 Git 差异、发行件身份、198 键处置快照和 18 个必保键；分开开发交付时与后续独立结果。
- `docs/TESTING.md`：真实构建、定向与完整离线，模拟与实机边界。脚本 `scripts/check_collaboration_docs.py` **只核文档**，不调用游戏、GitHub 服务或 CI。
- `docs/research/mod-compatibility/`：公开版矩阵、机制研究、覆盖评估、机器可读证据索引、版本/作者来源和续接方法；不含第三方制品。
- `docs/SERVER_DEVELOPMENT.md`：S0–S4 提案，不抢占主线实现；`docs/MAINTAINER_REVIEW.md` 列维护者动作和待审核的事项。
- [完整文件清单](COLLABORATION_FILES.txt)、[目录树](COLLABORATION_TREE.txt)和[交付时逐文件摘要](COLLABORATION_SHA256.txt)均从最终文件生成。摘要清单不列自身，ZIP 摘要随交付另报。以后编辑文件时默认运行不带 `--delivery` 的文档核验；`--delivery` 专用于检查这次原始交付。

## 本次核验边界

已逐字节核对冻结基线、候选源码树与打包源码、JAR、成品副本与内部摘要。开发包中 148 组原始结果的摘要及去重 ID 与交付记录一致：29,958 条（原版 14,407，争霸 D 15,551），相对旧包新增 42 条；是重新**核记录**，不是重新运行开发测试。核对了独立报告中 N01、N12/F12 的分支及 F38 P0；没有把旧批次或相邻分支的成功据为整项通过。K1–K19 的源码定位回查到对应候选文件与行范围。外部模组来源表保存的是学术/工程复核信息，这次没有重新下载或试运行第三方模组。源码/标记/摘要属于版本识别，不构成重新构建、法律鉴证或联机通过承诺。

**未执行：** 生产代码修改、游戏启动、重新编译成品、Git 推送、合并、发布、权限或部署变更。公审前请处理[维护者待确认项](MAINTAINER_REVIEW.md)。
