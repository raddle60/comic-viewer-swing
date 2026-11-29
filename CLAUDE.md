# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Project

漫画查看器 — a Swing desktop comic reader. The Java app is a thin viewer; **all site-specific scraping lives in JavaScript plugins** under `channels/*.js` that are executed by the Rhino JS engine.

## Build & Run

Maven is on PATH (`mvn`, Apache Maven 3.3.9):

```bash
mvn -o package          # builds target/comic-viewer-swing-1.0.0-jar-with-dependencies.jar
mvn -o test             # JUnit 4
mvn -o test -Dtest=RhinoTest   # single test
```

Dependencies are already in the local repo (`d:/maven/repository` per `~/.m2/settings.xml`), so `-o` (offline) works.

The plugin versions are pinned in `pom.xml` (compiler 3.11.0, resources 3.3.1, surefire 3.2.5, jar 3.3.0, assembly 2.2.1) so the build does not depend on the Maven version's defaults — Maven 3.2.5 and newer all work. Don't let a newer Maven bump these to versions that require Maven 3.6.3+; the locally installed one is 3.3.9.

Run the app **from the repo root** — the `channels/` directory is resolved as a relative path (`new File("channels")`), so the jar must be launched with the repo root as the working directory:

```bash
java -jar target/comic-viewer-swing-1.0.0-jar-with-dependencies.jar
```

- JDK 21 is installed; `pom.xml` compiles with `source/target 1.8`.
- `defaultGoal` is `package`; the assembly plugin builds `jar-with-dependencies` with main class `com.raddle.comic.swing.ComicViewer`.
- UI strings and code comments are in Chinese — match that style.
- Source files are CRLF; keep it that way (a stray LF-only rewrite makes the whole file show up in `git diff`).

## Architecture

```
com.raddle.comic
├── engine/            plugin host + model
│   ├── ComicPluginEngine   loads a .js file into a Rhino scope, invokes its functions
│   ├── HttpHelper          static HTTP fetch/save, exposed to JS as `httpclient`
│   ├── ChannelInfo         channel metadata (name/home/desc/index/scriptFile)
│   ├── ComicInfo           comicName + List<SectionInfo>
│   ├── SectionInfo         sectionId + name
│   ├── PageInfo            pageNo + filename + pageUrl
│   └── dom/               jsoup wrappers used by the plugin scripts
│       ├── DomDocument         parseHtml(html) → document with select()/query()
│       └── DomNode            node wrapper: text(), attr(), select(), hasClass() ...
├── swing/
│   ├── ComicViewer        main window: menus, keybindings, paging, fullscreen, scroll
│   ├── ContinuousScrollModel  continuous-scroll model: scroll position + page cache + preloading
│   ├── OpenComicDialog    pick channel → comic id → section → page
│   ├── WindowTitle        窗口标题的各个部分（状态、失败原因、下载进度）
│   └── RecentViewMenuItem recent-list menu entry (shows "最新章节xxx" in red when there's a new chapter)
├── RecentViewHelper    ~/.comic-view/recent-view.xml (last 30 reads)
├── RecentViewInfo     one entry of the recent-view list
├── ViewConfigHelper    ~/.comic-view/view-config.xml (continuous-scroll, seamless, continuous-download, fit-height, zoom flags)
├── XmlConfig          XMLConfiguration 子类，写配置文件用（见下）
└── LogWrapper          slf4j wrapper with `{}` placeholder substitution
```

### 配置文件（recent-view.xml / view-config.xml）

读还是 commons-configuration 的 `XMLConfiguration.load()`，**写必须用 `XmlConfig.saveTo(file)`，不要用 commons-configuration 自带的 `config.save(writer)`**。

自带的那个 `save()` 用 JDK 的恒等序列化器写文件，它会把标签之间的空白当成"空白文本节点"原样写回去，写的时候还把自己的缩进混进去——每存一次文件就多出一批空行，程序每启动一次（load 一次 + save 一次）文件就胖一圈。`recent-view.xml` 曾经涨到 1451 行，其中 1300 多行是空白。

`XmlConfig.saveTo()` 的做法：先 `createDocument()` 拿到 DOM（父类的方法是 protected，所以要子类化），把只含空白的文本节点删掉，再用同一个恒等序列化器 `indent=yes` 输出——没有混合内容了，缩进就正常了，文件干净而且大小不再变。删空白节点时只删"父元素还有子元素"的那些，元素的值本身就是空白时要留着，不然 `<comicName></comicName>` 会变成 `<comicName/>`，读回来 `null` 和 `""` 不一样。

`XmlConfig` 继承自 `XMLConfiguration`，里面有个同名的 `Node` 内部类，跟 `org.w3c.dom.Node` 冲突，代码里 `org.w3c.dom.Node` 要写全名。

`ComicViewer` holds all viewer state as fields (current channel/comic/section/page) and drives `ComicPluginEngine`; the dialog is a separate JDialog that talks to its own short-lived engine instance.

`OpenComicDialog` 打开的时候会把选中（最近看的那一）章滚到章节列表可视区域的中间：先 `ensureIndexIsVisible(0)` 回到顶部，再 `ensureIndexIsVisible(选中的下标 + 6)`，选中的那一章就落在中间了。`ensureIndexIsVisible` 只会滚最少的长度，所以必须先回到顶部，否则每次打开停在哪里都不一样。窗口刚显示出来时列表才有真实高度，所以滚动要等 `setVisible` 之后做（`scrollSelectedToMiddle`），列表还没布局好时重试几次。`windowOpened` 那个事件不能用，它只在窗口第一次显示时来一次。

### Continuous scroll (连续显示)

`ContinuousScrollModel` owns the scroll position and the page cache; `ComicViewer` only draws what it hands back.

- The scroll position is **page number + offset within that page**, never an offset into a stitched image. That is what makes it stable: rebuilding the image, a page finishing its download, or switching chapters cannot move the content.
- Pages are drawn one by one (`getVisiblePages`), not stitched into one tall bitmap. A page that is not loaded yet is simply not drawn and the model keeps the position, so it drops in when it arrives without a jump.
- `preload(viewportHeight)` downloads pages **in order** (forward pages first, then backward ones). Loading them in parallel let them finish out of order, and the first gap in the middle hid every page after it — that showed up as a blank band under the current page.
- `getAdjacentSection` finds the neighbouring chapter. The chapter list is **newest-first** (site order), so the next chapter is the one *before* it in the list. The viewer takes the list from `OpenComicDialog.getSections()` so both use the same order. The newest chapter is therefore the **first** element of the list — `OpenComicDialog` (default chapter, "最后章节" label) and the startup update check all use `sections.get(0)`.
- Switching chapters only happens after the new pages are fetched successfully; on failure the viewer stays put and can retry.

### Plugin contract (`channels/*.js`)

Each file defines a global `channel` object and four functions. `ComicPluginEngine.init()` evaluates the file in a fresh Rhino scope with three globals injected:

| Global | What it is |
|---|---|
| `httpclient` | `HttpHelper` — `getRemotePage(url, charset, headers)`, `postRemotePage(url, charset, headers, body)`, `saveRemoteImage(channel, comicId, sectionId, imageUrl, cacheFileName, headers)`, `saveRemotePage(url, headers, file)`, `writeNotFoundImage(channel, comicId, sectionId, imageUrl, cacheFileName)`, `isNotFound(e)`。这几个方法都另有一个末尾多带 `soTimeoutSec` 的重载：传数字表示本次请求的读取超时秒数，不传（`null` / `undefined`）或小于等于 0 时用默认超时 5 秒。`postRemotePage` 的请求体是字符串，`Content-Type` 固定是 `application/json` |
| `engine` | the `ComicPluginEngine` itself — used as `engine.eval(scope, script)` to run obfuscated/packed JS snippets scraped from a site and read the resulting object; `engine.parseHtml(html)` returns a DOM document |
| `log` | slf4j logger named `ChannelJs` |
| `parseHtml` | global function injected by `src/main/resources/dom.js` — `parseHtml(html)` parses HTML and returns a DOM document (same as `engine.parseHtml`) |

Functions the engine calls:

- `getSections(comicId)` → `{ comicName: String, sections: [{sectionId, name}] }`
- `getPages(comicId, sectionId)` → array of `{ pageNo, pageUrl, filename? }`
- `loadRemoteImage(comicId, sectionId, pageNo, imageUrl)` → downloads the image into the cache
- `channel` → `{ name, home, desc, index }`; `index` orders the channel dropdown

`getPages` may return placeholder `pageUrl`s (e.g. `http://site/1.jpg`) that `loadRemoteImage` later resolves to the real URL — the real download happens in `loadRemoteImage`, not `getPages`.

顶漫画（`channels/dingmanhua.com.js`）的章节列表页面上只列最近的一小部分（26 个），完整的章节列表要用它自己的 ajax 接口取：`POST https://www.dingmanhua.com/comic/{comicId}`，请求体 `{}`，返回 `{"code":0,"data":{"chapters":[{"id":…,"chapterName":…}]}}`。这个接口对请求头敏感，**必须带 `referer`**，否则返回的 json 是坏的。

### DOM 查询（jsoup）

`parseHtml(html)`（全局函数，等价于 `engine.parseHtml(html)`）用 jsoup 解析 HTML，返回一个文档对象，可以像 jQuery 一样按 CSS 选择器查节点：

```js
var doc = parseHtml(content);
var links = doc.select(".cbc-list li a");   // 返回 JS 数组
var title = doc.select("h1.title").text();  // 集合的 text() 是拼接
var href = links.attr("href");              // 取第一个节点的属性
var first = links.first();                  // 第一个节点，没有时 null
```

节点上的方法：`text()`、`ownText()`、`html()`、`outerHtml()`、`tag()`、`id()`、`className()`、`hasClass(cls)`、`attr(name)`、`setAttr(name, value)`、`absUrl(name)`、`select(css)`、`query(css)`、`children()`、`parent()`、`next()`、`element()`；文档额外有 `title()`、`location()`。

集合（数组）上的快捷方法：`each(fn)`（fn 收到下标和节点）、`first()`、`last()`、`text()`、`attr(name)`、`map(fn)`、`children()`。

实现分两层：Java 侧 `com.raddle.comic.engine.dom.DomDocument` / `DomNode` 包装 jsoup；`src/main/resources/dom.js` 在渠道脚本之前注入，负责把 Java 返回值转成真正的 JS 字符串和数组。**这一步不能省**：Rhino 1.7R4 里 Java 方法返回的 String 会被包成 `NativeJavaObject`（`typeof` 是 `"object"`、`.length` 不可用），Rhino 拼接出来的 `ConsString` 也不是 `java.lang.String`，直接强转会 `ClassCastException`。引擎侧取 JS 字符串统一走 `ComicPluginEngine.asString()`。

jsoup 不执行 JS，页面内容如果是前端渲染出来的就抓不到。

### Image caching

`httpclient.saveRemoteImage` writes to
`~/.comic-view/cache/img/<channelName>/<comicId>/<sectionId>/<filename>`.

`ComicViewer.loadImage` checks that path first, then calls `picEngine.loadRemoteImage(...)` to populate it. A `pageUrl` that looks like a local path (no `:` or a `X:` drive prefix) is read straight off disk with `ImageIO` instead.

Images are read with `ImageIO.read()`. The JDK only supports jpeg/png/gif/bmp/wbmp/tiff, so the project pulls in `com.twelvemonkeys.imageio:imageio-webp` — some sites (e.g. dingmanhua) only serve `.webp`, and without that plugin the reader returns null and the viewer shows "加载图片失败".

Logs go to stdout and `~/.comic-view/logs/comic-view.log` (logback, `src/main/resources/logback.xml`).

### 下载失败就跳过这一页

一页图片连续下载失败 3 次（`ContinuousScrollModel` 记的失败次数，下好了就清掉），就弹框问用户「连续下载失败多次，是否跳过这一页？」。

- 选择跳过：生成一张 600x200 的 "图片不存在" 图（`HttpHelper.writeNotFoundImage`）写进缓存目录，用它代替真正的图片。图片已经在本地了，`isCached` 就是true，下次不会再去远程下载这一页。
- 选择不跳过：把失败次数清掉，再失败 3 次才问一次，免得框一个接一个地弹。
- 跳过的页在换章、换漫画时要清掉（`skippedPages`），页码是每一章自己的。
- 本地路径的图片（不是远程地址）不能跳过 —— 那个文件就是用户的文件，不能拿 not found 的图覆盖掉。

渠道脚本也可以自己写占位图，判断这一页是真的下不来了就不用再反复试：

```js
// cacheFileName 要和下载图片时用的名字一样，不然界面找不到
httpclient.writeNotFoundImage(channel.name, comicId, sectionId, imageUrl, pageNo + ".webp");
```

写完这一页在本地就有了，`isCached` 为 true，界面不会再远程下载它。

服务器返回的不是200时，下载方法抛的是 `HttpStatusException`。脚本里 catch 到以后用 `httpclient.isNotFound(e)` 判断是不是404（其它原因比如超时不算）：

```js
try {
	httpclient.saveRemoteImage(channel.name, comicId, sectionId, url, pageNo + ".webp", headers, 30);
	return;
} catch (e) {
	if (httpclient.isNotFound(e)) {
		// 这一页真的没有了
	}
}
```

### 下载后续章节

打开漫画的对话框里，「获取」按钮后面有「下载后续章节」按钮。

- 从**选中的那一章**开始，把故事里后面（更新的）那些章节的图片都下到本地缓存。章节列表是**倒序**的（第一个是最新的一章），所以这些章节在列表里是排在选中项**前面**的，下载时从选中项一路往前下。
- 点了先弹确认框，告诉你一共会下多少章，确认了才下。
- 单独起一个线程（`download-chapters`），窗口还能用。下载期间按钮是灰的。
- 某一页下不来就跳过，接着下下一页；**连续失败 3 页**就停下来，剩下的不下了。
- 进度显示在窗口标题上（`WindowTitle` 的 `chapterDownloadProgress`，跟连续下载的进度是分开的两项，不会互相冲掉），下完就不显示了。
- 进度的话是"下载后续章节 2/10 已下载12/40页"，**每下完一页就更新一次**。页数是**当前正在下的这一章**的，不是所有章加起来——每一章的页面信息是下到那一章的时候才拿到的，本来也拿不到别的章的页数。
- 没在主窗口打开过漫画的时候（`channelInfo` 是 null），标题里没有基本信息，但下载进度照样要显示出来——`ComicViewer.refreshTitle()` 以前会在这里直接返回，把进度一起吞掉了。
- 确认框上的话要写清楚「一共多少章」和「从哪一章到哪一章」，不然看到个数字会以为是下到第几章（`buildDownloadMessage`）。

下载的代码拆成两部分：界面上的 `downloadChapters(ChapterDownloader, comicId, sections)` 只管逻辑（跳过失败的页、连续失败三次就停），真正下载用 `EngineDownloader`（走插件引擎）。测试用假的 `ChapterDownloader` 来验证逻辑，不用连网络。

### HTTP 连接池

`HttpHelper` 用一个全局的 `CloseableHttpClient`，keep-alive 默认就是开着的：HTTP/1.1 持久连接，响应实体读完以后连接放回池子里，下一个请求接着用（`getRemotePage` 用 `EntityUtils.toString`，`saveRemotePage` 用 `IOUtils.copy` + `EntityUtils.consume`，所以连接都会还回池子）。

站点本身往往限制并发，所以连接池是自己建的（`PoolingHttpClientConnectionManager`）：

- 同一个站点最多 4 条并发连接（`defaultMaxPerRoute`），全部加起来最多 20 条（`maxTotal`）。HttpClient 自己的默认值是每站点 2 条。
- 从池子里取连接最多等 10 秒（`connectionRequestTimeout`）。同时下好几页时会排队等连接，等不到就报 `Timeout waiting for connection from pool`，看起来像被限流。默认的 1 秒太短。
- 连接超时 5 秒（`connectTimeout`），默认的 1 秒容易失败。
- `setValidateAfterInactivity(2000)`：池子里放了超过 2 秒的连接，用之前先探一下是不是被服务器关掉了，是就丢掉重连。
- `evictIdleConnections(30s)` + `evictExpiredConnections()`：定期清掉闲置太久、服务器已经关掉的连接。

单次请求的超时用 `RequestConfig.copy(默认配置)` 改，不要从头建 —— 单次请求的配置会整个替换默认配置，从头建会把连接池等待时间、连接超时都退回默认值。

### Rhino threading notes

`Context` is thread-local. `ComicPluginEngine.close()` calls `Context.exit()` — always close the engine in a `finally` block, and note that `init()` throws `IllegalStateException` if called twice on the same engine. `loadRemoteImage` may be called from a background thread and does `Context.enter()` itself.

`getPages` 同样可能被后台线程调用（换章时就是），调用方要自己 `Context.enter()` / `Context.exit()`，见 `ComicViewer.loadNextSection`。

The startup update check spawns a thread that re-reads each recent comic's last section id so the "最近打开" menu can flag `有更新`.

### 「最近打开」菜单

渠道经常变，以前打开过的渠道可能已经不在了（脚本被删掉或者改了名）。所以：

- 渠道不在的记录，菜单项**禁用掉**（灰的，点不了），后面加上「（渠道不存在）」，鼠标停上去有提示说明是哪个脚本没了。判断渠道在不在是按脚本的文件名在 `channels` 目录里找（`ComicPluginEngine.getChannelScriptNames`），跟打开记录时找渠道的方式一致。
- 菜单每次打开都要重新建一遍：菜单项上要显示最新章节，那个信息是后台线程查出来的，菜单建好以后才查到的也得等下次打开才显示出来。`JMenu` 的菜单项是加在它的**弹出菜单**里的，`menu.getComponent(0)` 永远是 null，所以不能用它来判断菜单是不是空的。
- 界面上没有删除记录的功能，渠道没了的记录只能手动改 `~/.comic-view/recent-view.xml` 删掉。

## Viewer controls

Arrows/space/Enter scroll (auto page-advance at the bottom), ←/→/PageUp/PageDown page, Home/End jump to first/last, Ctrl+arrows pan, Ctrl+Enter fullscreen, Esc exit fullscreen, Ctrl+G goto page, F5 refresh, M hide menu bar.

The mouse wheel scrolls 150px per notch and is animated (the target accumulates, a 16ms timer eases towards it) instead of jumping. Dragging cancels that animation.

View menu (查看):

| Item | What it does |
|---|---|
| 连续显示 | continuous scroll — pages are drawn one below the next, scrolling across page boundaries |
| 无缝显示 | remove the gap between pages (continuous mode only) |
| 连续下载 | after a page is downloaded, keep going until the chapter is done or it fails |
| 缩放 | zoom 0–150% in 25% steps, 150% at the top; combines with "适合高度" |
| 适合高度 | scale each page to the pane height |

Scrolling to the end of a chapter switches to the next one directly — there is no confirmation prompt, the progress dialog while the new chapter is fetched is enough of a signal. If the next chapter cannot be fetched the viewer stays where it is and can be retried (scroll away and back to the end).

### 窗口标题

标题由几部分组成：基本信息（渠道、漫画、章节、页码）、加载失败的原因、正在做的事（`loading`、`正在翻页`）、连续下载的进度（`已下载 12/30`）。

以前各处都是直接 `frame.setTitle(...)`，改一处就把别处的信息冲掉了。现在这些部分放在 `WindowTitle` 对象里，各处只改自己关心的那一部分（`title.setStatus(...)` 等），改完调 `ComicViewer.refreshTitle()`，由 `buildTitle()` 统一按属性拼出来显示。加新的标题内容时，加一个属性 + 在 `buildTitle()` 里拼上就行，**不要再直接 `frame.setTitle()`**。

Switching chapters has to fetch the new chapter's page list, which is a network call. It runs on a background thread (`ComicViewer.loadNextSection`) and a **modal progress dialog** ("正在加载下一章…") blocks the main window while it runs — the user can't scroll, press keys or click around halfway through, so the page number and the chapter can't get out of sync. The pages are only swapped in once the whole list came back (`applyLoadedSection`); on failure the viewer stays on the old chapter and the error is shown after the progress dialog is closed.
