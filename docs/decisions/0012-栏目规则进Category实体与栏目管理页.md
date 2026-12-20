# 0012 栏目规则进 Category 实体（Room v7）与「栏目」管理页

- 日期：2026-12-20
- 状态：已采纳（模拟器验证：v6 库覆盖安装迁移成功、AI 补全与保存回读正常）

## 背景

PRD 第 130 行要求「每个分类可定义：内容目的、默认长度、语气、语速、音色、音乐、原创比例、重复冷却、事实规则、禁止内容和示例，用户可自定义栏目，AI 提议分类时生成名称、标签、生成规则、示例及推荐搭配」。此前 `Category` 只有 id / name / description / sortOrder / builtin / cooldownDays，没有任何编辑界面；`ContentGenerator.byCategory` 用写死的默认方向，方案段的 `musicHint` 之外没有地方告诉 AI 和播放器「这个栏目要什么」。

## 决策

1. 规则字段直接加在 `Category` 实体上（purpose / defaultLength / tone / pace / voiceHint / musicHint / originalRatio / factRule / forbidden / example），全部可空；**空串 = 沿用引擎按栏目类型的默认值**。不另建规则表：规则与栏目一对一，拆表只增加 join 和迁移复杂度。
2. Room v6 → v7 用 `ALTER TABLE categories ADD COLUMN` 逐列迁移（`MIGRATION_6_7`），schema 导出到 `app/schemas/.../7.json`；覆盖安装必须保留用户数据（约定 4）。
3. 读取方：`ContentDirector` 组 `GenerationRequest` 时，篇幅用 `rule.defaultLength`（空则 `ContentSpec.rangeOf(categoryId)`），语气进 styles、禁止项进 forbiddenTopics、其余规则并成一条「栏目规则（用户定义）」事实进 knowledgeFacts；`PlaybackService.prefetchBedMusic` 在方案段没写 `musicHint` 时回退栏目的 `musicHint`。
4. 界面：节目编排页头「栏目」→ 列表 / 编辑 / 删除（内置栏目不能删；非空栏目先移走素材）。「AI 补全规则」= `CreativeAssistant.categoryRule` 只填当前为空的字段，产物留在表单里，点保存才落库（约定 13：AI 产物先进草稿）。AI 建议新栏目（`CategoryDraft`）顺带产出 purpose / tone / example / music 进新栏目。
5. `defaultLength` 用「500-900」这类区间字串而不是两个整数列：与 `GenerationRequest.lengthRange`、`ContentSpec` 同一格式，少一层转换；解析失败 `ContentGenerator` 会回退 `ContentSpec`。

## 影响

- 覆盖升级路径多一步迁移；模拟器用 v6 真实库（113 条素材）验证过，真机装机时同样走这条路。
- 栏目规则现在同时影响 AI 写稿与底乐选曲；规则留空的栏目行为与之前完全一致。
- 未做：栏目规则的单元测试（`ContentDirector` 的请求组装是私有流程，靠模拟器 mock-llm 链路与拉库核对覆盖）。

