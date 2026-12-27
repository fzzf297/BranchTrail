# 循枝 BranchTrail

**0.3.0 · IntelliJ IDEA 插件**

从一个 Spring MVC 接口出发，逐层展开 Java 分支、Service 实现、Mapper 和 MyBatis SQL。双击节点即可回到对应源码。插件使用 IDEA 的索引和 Java PSI 在本地分析，无需启动业务服务，不执行 SQL，不上传或改写业务代码。

## 安装与使用

- **IDEA**：插件声明的最低版本为 2024.3，需启用 Java 插件。已在 IDEA 2025.3.2 确认加载。
- **项目 JDK**：可阅读 JDK 8 项目的 Java 源码，无需更换项目或本机的 JDK。

1. 按下方步骤构建安装包，或使用已有的 `ControllerMap-0.3.0.zip`。GitHub 的 **Download ZIP** 是源码包，不能直接安装。
2. 打开 **Settings → Plugins → ⚙ → Install Plugin from Disk**，选择安装包。当前预览版未签名，升级后重启 IDEA。
3. 在 Java 项目中打开 **View → Tool Windows → Controller Map**。插件列表中显示为 **循枝 BranchTrail**，工具窗口沿用原名。
4. 展开 **业务入口 → HTTP 接口**，选择 Controller 进入导图。首页其余七个分类标为「后续版本」。

## 从接口读到 SQL

可按类名、全限定名、方法签名、路由或注释搜索。只命中部分方法时，点「查看全部接口」解除筛选。

以 `return R.ok(service.save(order))` 为例，点击返回语句旁的 `+` 查看调用目标，再展开实现方法，沿业务分支找到 Mapper。展开 Mapper 方法可以查看 SQL 模板，双击 SQL 节点定位到 XML 或注解。

| 操作 | 效果 |
| --- | --- |
| 点击节点旁的 `+` 或 `−` | 只展开或折叠选中节点。先展开 `try / catch` 分组，再单独查看各分支。 |
| 双击节点或按 Enter | 语句跳到调用处，实现节点跳到方法声明。 |
| 显示顺序语句 | 展开默认聚合的普通赋值、简单 setter 等语句。 |
| 返回 / HTTP 接口 | 恢复之前的目录或搜索结果。每个项目在会话内保留最近 10 个导图视图。 |
| 重置 | 清空搜索和导图状态，回到项目首页，不重新扫描。 |
| 刷新 | 修改源码后重新扫描，保留搜索和有效目录，重新折叠方法。 |

### 试读一个分支

把 [OrderController.java](examples/OrderController.java) 放到临时 Spring Web 项目 Java 源码根目录下的 `sample` 目录。搜索 `/api/orders`，依次展开 `create` → `if (service.exists(code))` → `false · else`。此时可以看到 `service.create(code)`，而 `true` 分支仍保持折叠。示例只包含服务接口，查看实现和 SQL 需要项目中存在相应源码与映射。

## 识别范围

- 识别 Java 源码直接声明的 Spring `@Controller`、`@RestController`、`@RequestMapping` 及常用 HTTP 方法映射。路径常量保留为表达式。暂不解析继承映射、自定义组合注解或 Kotlin。
- 按项目索引解析 Java 调用。抽象方法存在多个实现时列出候选，循环调用停止展开。运行时代理、外部依赖和无法解析的调用可能没有下一级。
- MyBatis XML 按 `namespace` 和语句 `id` 匹配，可展开同文件内直接引用的 SQL 片段。也支持直接声明的 `@Select`、`@Insert`、`@Update`、`@Delete`。动态标签和参数保留原样，框架运行时生成的 SQL 不在展示范围内。

## 从源码构建

需要含 Java 插件的 IDEA、可用的 `java`、`javac`、`jar`、Bash 和 zip。以下 macOS 示例在子 Shell 中使用 IDEA 自带的编译器，并从 Homebrew OpenJDK 补充打包工具，不改变当前终端的默认环境。

```bash
(
  export JAVA_HOME="/Applications/IntelliJ IDEA.app/Contents/jbr/Contents/Home"
  export PATH="$JAVA_HOME/bin:/opt/homebrew/opt/openjdk/bin:$PATH"
  bash build.sh "/Applications/IntelliJ IDEA.app"
)
```

Linux 可将参数换成含 `lib` 和 `plugins/java/lib` 的 IDEA 安装目录。也可通过 `IDEA_SDK_CP` 指定完整 SDK 类路径。构建产物位于 `dist/ControllerMap-0.3.0.zip`。
