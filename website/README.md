# NOT Toolbox 官网静态站点

这是 NOT Toolbox 的产品官网静态目录，定位为 **多包管理器跨平台桌面工作台**。

## 视觉与内容规范

- 采用黑白高对比、直角边框、左侧竖线标题与细分隔线的视觉体系，视觉语言参考 HOE Team 官网。
- 主色为纯黑、纯白与中性灰，仅在产品标识与公告、首屏中的“智能”文字保留强调色；两处“智能”均使用渐变文字。
- 文案采用正式、客观的产品说明，功能描述以“支持范围、运行机制、执行边界”为主。
- 页面不展示装饰性编号、英文小标、分辨率标记或无实际信息量的元文本。
- 功能展示统一使用实机截图资源，不再通过 HTML 拼装产品界面示意。
- 当前已接入 5 张桌面端实机截图，原始分辨率均为 2160 × 1278；截图框按原始比例展示，避免裁切界面边缘。
- 首屏 Dashboard 截图采用无边框展示，其余功能截图保留直角边框。

## 实机截图清单

页面中的每个截图位都带有 `data-screenshot-slot` 标识，便于后续维护与替换。

| 截图位 | 当前文件 | 用途 |
|---|---|---|
| `hero-dashboard` | `screenshots/introduce1-dash.png` | 首屏：Dashboard 概览界面 |
| `feature-agent-chat` | `screenshots/introduce3-ai_chat.png` | 智能工作流：AI Agent 对话与工具调用 |
| `feature-recommend` | `screenshots/introduce2-recommend.png` | 核心能力：软件推荐与快捷安装 |
| `feature-package-management` | `screenshots/introduce4-pm.png` | 核心能力：已安装软件包管理 |
| `feature-terminal` | `screenshots/introduce5-n_console.png` | 核心能力：多会话集成终端 |

后续替换截图时，请保持 2160 × 1278 或相同比例，并同步更新 `<img>` 的 `src`、`width`、`height` 与 `alt` 文本。

## 响应式适配

站点已覆盖桌面端、平板与移动端：

- `1120px` 以下：首屏与核心能力卡片切换为单列布局。
- `1040px` 以下：主导航切换为移动端菜单，支持 Esc 关闭、点击外部关闭及窗口恢复后自动收起。
- `980px` 以下：智能工作流、开源说明与下载区域切换为单列布局。
- `760px` 以下：规格表、页脚与工具面板按移动端重新排布，统计区切换为两列。
- `560px` 以下：按钮全宽显示，截图边框、内边距和标题字号同步收紧。
- `420px` 以下：页头精简为品牌与菜单按钮，页脚链接改为单列。

样式同时处理了 `safe-area-inset-bottom`、横向代码滚动与长文本换行，避免小屏设备出现横向溢出。

## 本地预览

站点没有构建步骤，也没有第三方运行时依赖。图标通过外部 SVG sprite 引用，请使用本地静态服务器预览（部分浏览器会拦截直接双击 `index.html` 时的跨文件 SVG 引用）：

```bash
python3 -m http.server 8080 --directory website
```

然后访问 `http://localhost:8080`。

## 文件结构

```text
website/
├── index.html                  # 页面结构与内容
├── styles.css                  # 视觉系统、动效与响应式布局
├── script.js                   # 导航、复制与滚动交互
├── README.md
└── assets/
    ├── logo.png                # 项目徽标
    ├── icons.svg               # SVG 图标 sprite（菜单、箭头、GitHub 等）
    ├── fonts/
    │   ├── OFL.txt             # Poppins 字体许可文本
    │   ├── Poppins-Medium.ttf  # Poppins 字体，OFL 许可
    │   └── Poppins-Bold.ttf    # Poppins 字体，OFL 许可
    └── screenshots/
        ├── introduce1-dash.png       # Dashboard 概览
        ├── introduce2-recommend.png  # 软件推荐
        ├── introduce3-ai_chat.png    # AI Agent 对话
        ├── introduce4-pm.png         # 包管理
        └── introduce5-n_console.png  # 集成终端
```

## 交互

- 顶部公告 Banner 可关闭，关闭状态通过 `localStorage` 持久化
- 移动端折叠导航与键盘关闭
- 构建命令与发布公钥指纹一键复制
- 滚动进入动画与减少动态效果偏好适配

## 部署

`website/` 是完整的静态目录，可直接部署到 GitHub Pages、Cloudflare Pages、Netlify 或任意静态 Web 服务器。若部署到 GitHub Pages，将发布目录设置为 `website` 即可。
