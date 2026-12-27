# Controller Map 0.1.0

用于按接口阅读 Java Spring MVC 控制层的 IntelliJ IDEA 插件。使用 IDEA 的 Java PSI 读取源码，不调用 AI，不运行项目，不上传或改写业务代码。

## 使用要求

- **IntelliJ IDEA**：2024.3 或更高版本，需启用 Java 插件。
- **项目 JDK**：可以查看 JDK 8 项目的源码。插件使用 IDEA 自带的运行环境，无需更换项目或本机的 JDK。

## 试用

1. 确认 IDEA 满足上述版本要求。此预览版未签名，建议先在测试项目使用。
2. 在 Settings → Plugins → 齿轮 → Install Plugin from Disk 选择 ControllerMap-0.1.0.zip（不是源码包），按 IDE 提示操作。
3. 打开 Java 项目，等待索引，选择 View → Tool Windows → Controller Map。先打开某个控制器文件再打开工具窗口，会优先选中该类。可用类名、方法名、路径或注释搜索。
4. 左侧选择类，右侧只列出映射方法。点方法旁的 + 展开这一条逻辑，继续点分支的 + 查看内部语句。双击节点或点「定位源码」打开对应源码位置。拖动画布空白处平移。源文件修改后点「刷新」。
5. 想快速试用，可把 examples/OrderController.java 复制到临时 Spring Web 项目的 Java 源码根目录下的 sample 目录。它只用于静态阅读，不是可运行的服务。搜索 /api/orders，打开 create → if (service.exists(code)) → false · else，看到 service.create(code) 时另一个分支应仍折叠。双击此节点检查是否定位到调用处。

## 识别边界

- Java 源码中直接声明的 Spring @Controller、@RestController 与 @RequestMapping、@GetMapping、@PostMapping、@PutMapping、@PatchMapping、@DeleteMapping。按名称和导入识别，非运行时 Spring 路由注册表，路径常量保留为表达式。暂不解析继承、接口映射、自定义组合注解或 Kotlin。
- 展示控制层方法的语句结构、条件、循环、调用和返回等。按源码结构而非运行时路径排列，不推演分支可达性，不进入被调用方法的实现。默认折叠部分简单赋值、普通 setter 等，可打开「显示顺序语句」查看。
- 读取已有的紧邻源码注释，不支持写入个人笔记。没有后台定时扫描；手动刷新会重新生成图并清空展开状态。

## 源码构建

仅安装时无需自行编译。如需从源码构建，macOS 示例命令如下。

    bash build.sh "/Applications/IntelliJ IDEA.app"

Linux 传入含 lib 和 plugins/java/lib 的 IDE 安装目录。产物在 dist/。也可用 IDEA_SDK_CP 传入绝对路径组成的 SDK classpath，脚本不会自动下载依赖。

在配好兼容的 Java PSI 及其运行时依赖后，运行 bash build.sh "/Applications/IntelliJ IDEA.app" test，或使用 IDEA_SDK_CP 指定完整依赖并运行 bash build.sh "" test。测试从本目录读取 examples，生成 map-*.png。测试使用 JavaCoreApplicationEnvironment 与无窗口 Swing 检查节点、折叠和源码偏移，并不覆盖完整 IDE 的插件加载、索引扫描或真实编辑器导航。不同字体可能影响图形坐标测试。

src/main/java/dev/controllermap/ 下：MapToolWindow 负责工具窗口、索引和跳转，SpringReader 解析源码，Node 是节点模型，MindMap 负责绘图与交互。
