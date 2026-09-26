<%--
  管理端智能问答页（spec §7.1）。
  左侧对话区 + 右侧引用区；底部为管理端独有的「重建知识库」按钮与知识库状态行。

  导航：本次界面重构已把横向导航改为左侧竖版侧边栏（WEB-INF/jspf/sidebar.jspf），
  本页静态包含它；侧边栏自行按请求路径判定高亮，本页无需再传 activeMenu。
--%>
<%@ page contentType="text/html;charset=UTF-8" language="java" %>
<%@taglib prefix="c" uri="http://java.sun.com/jsp/jstl/core" %>
<html>
<head>
    <title>智能问答</title>
    <meta name="viewport" content="width=device-width, initial-scale=1">
    <link rel="stylesheet" href="css/bootstrap.min.css">
    <%-- 界面皮肤：基础皮肤在前，主题覆盖在后（同特异性靠顺序决定覆盖） --%>
    <link rel="stylesheet" href="css/neo-brutalism.css?v=2">
    <link rel="stylesheet" href="css/notion-note.css?v=2">
    <script src="js/jquery-3.2.1.js"></script>
    <script src="js/bootstrap.min.js" ></script>
    <%-- 风格切换：在 head 内同步把 data-appearance 写到 <html> 上，
         使样式表生效时属性已就位，避免首屏"先粗野后变笔记"的闪烁 --%>
    <script src="js/appearance.js?v=2"></script>
    <style>
        body{
            background-color: rgb(240,242,245);
        }
        /* 导航栏是 fixed 的（沿用 admin_main.jsp 的写法），内容需要让出高度 */
        #ragMain{
            padding: 70px 15px 15px;
        }
        #chatBox{
            height: 380px;
            overflow-y: auto;
        }
        #refBox{
            height: 380px;
            overflow-y: auto;
        }
        .rag-who{
            display: block;
            color: #888;
            font-size: 12px;
            margin-bottom: 2px;
        }
        .rag-bubble{
            margin-bottom: 0;
            padding: 8px 12px;
            word-break: break-all;
        }
    </style>
</head>
<body class="neo">
<%-- 导航栏（Task 7 抽取为共享片段，含「智能问答」入口） --%><c:set var="activeMenu" value="rag"/><%@ include file="/WEB-INF/jspf/sidebar.jspf" %>

<div id="ragMain">
    <div class="row">
        <div class="col-md-7">
            <div class="panel panel-primary">
                <div class="panel-heading">
                    <h3 class="panel-title">对话</h3>
                </div>
                <div class="panel-body">
                    <div id="chatBox"></div>
                </div>
                <div class="panel-footer">
                    <div class="input-group">
                        <input type="text" id="question" class="form-control" placeholder="输入问题，例如：有哪些东野圭吾的书？">
                        <span class="input-group-btn">
                            <button type="button" id="askBtn" class="btn btn-primary">提问</button>
                        </span>
                    </div>
                    <div style="margin-top: 6px">
                        <span id="askLoading" class="text-muted" style="display: none">
                            <span class="glyphicon glyphicon-refresh"></span>&nbsp;正在检索并生成回答，请稍候…
                        </span>
                        <span id="askTip" class="text-danger"></span>
                    </div>
                </div>
            </div>
        </div>
        <div class="col-md-5">
            <div class="panel panel-default">
                <div class="panel-heading" style="background-color: #fff">
                    <h3 class="panel-title">引用来源</h3>
                </div>
                <div class="panel-body">
                    <div id="refBox"></div>
                </div>
            </div>
        </div>
    </div>

    <%-- 管理端独有：重建知识库 + 知识库状态（spec §7.1、§5.1）。读者端没有这一段。 --%>
    <div class="row">
        <div class="col-md-12">
            <div class="panel panel-default">
                <div class="panel-body">
                    <button type="button" id="rebuildBtn" class="btn btn-warning">重建知识库</button>
                    <span id="statusLine" class="text-muted" style="margin-left: 15px"></span>
                    <div id="rebuildTip" class="text-danger" style="margin-top: 6px"></div>
                    <div id="statusError" class="text-danger" style="margin-top: 6px"></div>
                </div>
            </div>
        </div>
    </div>
</div>

<script>
    var CTX = "${pageContext.request.contextPath}";

    $(function () {
        renderReferences(null);
        loadStatus();

        $("#askBtn").click(ask);
        $("#question").keydown(function (event) {
            // 回车即提问；中文输入法组词期间的回车不触发（keyCode 229）
            if (event.keyCode === 13 && !event.originalEvent.isComposing) {
                ask();
            }
        });
        $("#rebuildBtn").click(rebuild);
    });

    // ---------------- 提问 ----------------

    function ask() {
        if ($("#askBtn").prop("disabled")) {
            return;
        }
        var question = $.trim($("#question").val());
        if (question === "") {
            $("#askTip").text("请输入要查询的问题");
            return;
        }

        $("#askTip").text("");
        appendMessage("我", question, false);
        $("#question").val("");
        setAsking(true);

        $.ajax({
            url: CTX + "/api/rag/admin/ask",
            type: "POST",
            // 显式声明 UTF-8：中文问题必须原样送到服务端（web.xml 的 encodingFilter 也是 UTF-8）
            contentType: "application/x-www-form-urlencoded; charset=UTF-8",
            data: "question=" + encodeURIComponent(question),
            dataType: "json",
            success: function (res) {
                handleAnswer(res);
            },
            error: function () {
                // 网络/服务端异常：给一句可读提示，绝不把异常栈或空白气泡留给用户。
                // 引用区一并清空 —— 留着上一轮的来源会让人以为它们属于这个失败的问题
                appendMessage("助手", "智能问答暂时不可用，请稍后重试", true);
                renderReferences(null);
            },
            complete: function () {
                setAsking(false);
            }
        });
    }

    /** 统一处理 ask 的响应。HTTP 恒为 200，业务状态在 stateCode 里。 */
    function handleAnswer(res) {
        var code = stateCodeOf(res);
        if (code === "200") {
            appendMessage("助手", res.answer, res.degraded === true);
            renderReferences(res.references);
            return;
        }
        if (code === "403") {
            appendMessage("助手", msgOf(res, "请先登录"), false);
            renderReferences(null);
            // 只提示不跳转是个死胡同：用户照提示"重新登录"也没有入口（本页没有登录表单）。
            // spec §7.2 要求把用户真的送到登录页去。留一小段延迟是为了让上面那句提示先
            // 渲染出来 —— 立刻换页的话用户只看到登录页，不知道刚才发生了什么。
            $("#askTip").text("登录状态已失效，正在前往登录页…");
            window.setTimeout(function () {
                // 与 index.jsp 同一种跳法；用 CTX 而非裸相对路径，与页面上其余 URL 的约定一致
                window.location.href = CTX + "/login.html";
            }, 800);
            return;
        }
        if (code === "401") {
            // 已登录，但登的是读者账号 —— 本页只服务管理员。
            // **这里刻意不跳登录页**：端别不符是重登解决不了的，
            // 跳过去只会让用户在登录页反复重登却始终进不来（曾经就是这个死循环）。
            // 正确做法是原地说清"需要哪一类账号"，并给一个能真正解决问题的出口。
            appendMessage("助手", msgOf(res, "此功能仅管理员可用"), false);
            renderReferences(null);
            $("#askTip").html('当前登录的是读者账号，本页需要管理员账号。'
                + '<a href="' + CTX + '/logout.html">点此退出后换管理员账号登录</a>。');
            return;
        }
        if (code === "503") {
            appendMessage("助手", msgOf(res, "智能问答未启用"), false);
            renderReferences(null);
            $("#askTip").text("智能问答未启用，请联系管理员。");
            return;
        }
        // 未知状态码：同样给一句可读提示，不留空气泡
        appendMessage("助手", msgOf(res, "智能问答暂时不可用，请稍后重试"), true);
        renderReferences(null);
    }

    function setAsking(asking) {
        $("#askBtn").prop("disabled", asking);
        if (asking) {
            $("#askLoading").show();
        } else {
            $("#askLoading").hide();
        }
    }

    // ---------------- 渲染 ----------------

    /**
     * 往对话区追加一条消息并滚到底部。
     * 文本一律走 jQuery 的 .text()（即 textContent），因此回答里的尖括号、引号不会被当成 HTML 解析。
     */
    function appendMessage(who, text, degraded) {
        var $bubble = $("<div/>").addClass("rag-bubble");
        if (degraded) {
            // 降级：答案不是大模型生成的 —— 用 Bootstrap 的 warning 配色与普通回答区分开
            $bubble.addClass("alert alert-warning");
            $bubble.append($("<span/>").addClass("glyphicon glyphicon-exclamation-sign")
                    .attr("title", "未经大模型生成"));
            $bubble.append(document.createTextNode(" "));
        } else if (who === "我") {
            $bubble.addClass("alert alert-success");
        } else {
            $bubble.addClass("alert alert-info");
        }
        $bubble.append(document.createTextNode(text == null ? "" : String(text)));

        var $msg = $("<div/>").addClass("rag-msg");
        $msg.append($("<span/>").addClass("rag-who").text(who));
        $msg.append($bubble);

        var $box = $("#chatBox");
        $box.append($msg);
        $box.scrollTop($box[0].scrollHeight);
    }

    /**
     * 渲染引用来源。
     *
     * <p>Ruling K：只有 docType === "book" 才渲染成可点击的详情页链接。
     * 语料里的 22 个分类（class）的 sourceId 是 1–22，与图书的 8 位 id 不重叠，
     * 拼成 bookdetail.html?bookId=9 会指向一本不存在的书；分类没有详情页，
     * 因此仍然展示标题与相似度，但渲染为不可点击的文本。
     */
    function renderReferences(references) {
        var $box = $("#refBox").empty();
        if (!references || references.length === 0) {
            $box.append($("<p/>").addClass("text-muted").text("本次提问没有引用来源。"));
            return;
        }
        var $list = $("<ul/>").addClass("list-group");
        $.each(references, function (index, ref) {
            if (!ref) {
                return;
            }
            var $item = $("<li/>").addClass("list-group-item");

            if (ref.docType === "book") {
                // text-primary 只是为了让人一眼看出"这条能点"：
                // .list-group-item 里的 a 默认是 #555，与旁边的分类纯文本分不出来
                $item.append($("<a/>").addClass("text-primary")
                        .attr("href", "bookdetail.html?bookId=" + encodeURIComponent(ref.sourceId))
                        .text(ref.title));
            } else {
                // 分类：有检索价值，但没有详情页 —— 不可点击，并注明原因
                $item.append($("<span/>").text(ref.title));
                $item.append(document.createTextNode(" "));
                $item.append($("<span/>").addClass("label label-default").text("分类"));
            }

            $item.append($("<span/>").addClass("badge").text(scoreText(ref.score)));
            $list.append($item);
        });
        $box.append($list);
    }

    /** 相似度只作参考，保留两位小数；非数字时不给误导性的数字。 */
    function scoreText(score) {
        var value = Number(score);
        if (isNaN(value)) {
            return "—";
        }
        return value.toFixed(2);
    }

    // ---------------- 管理端独有：知识库状态与重建 ----------------

    function loadStatus() {
        $("#statusLine").text("知识库状态：加载中…");
        $.ajax({
            url: CTX + "/api/rag/admin/status",
            type: "GET",
            dataType: "json",
            success: function (res) {
                var code = stateCodeOf(res);
                if (code !== "200") {
                    $("#statusLine").text("");
                    $("#statusError").text(msgOf(res, "知识库状态暂时无法获取"));
                    return;
                }
                $("#statusLine").text(statusText(res));
                $("#statusError").text(res.lastError ? ("上次构建失败：" + res.lastError) : "");
            },
            error: function () {
                $("#statusLine").text("");
                $("#statusError").text("知识库状态暂时无法获取");
            }
        });
    }

    function statusText(res) {
        var count = Number(res.docCount);
        var text = "知识库状态：" + (isNaN(count) ? 0 : count) + " 篇文档";
        // 措辞刻意不说"未构建"：lastUpdated 只在**本次进程内发生过变更**的重建后才有值
        // （IndexService.recordSuccess 只在 hasChanges() 时记时间），因此
        // "docCount>0 但没有时间"是一个正常可达的状态，说成"未构建"就与前面的计数自相矛盾。
        // docCount 才是"建没建"的权威信号，这里只陈述时间戳本身缺不缺。
        return res.lastUpdated ? (text + " · 最后更新 " + res.lastUpdated)
                : (text + " · 尚未记录更新时间");
    }

    function rebuild() {
        if ($("#rebuildBtn").prop("disabled")) {
            return;
        }
        $("#rebuildBtn").prop("disabled", true);
        $("#rebuildTip").text("正在重建知识库，请稍候…").removeClass("text-danger").addClass("text-muted");

        $.ajax({
            url: CTX + "/api/rag/admin/rebuild",
            type: "POST",
            dataType: "json",
            success: function (res) {
                // disabled / failed / 正常三种结论都是 stateCode:"200"，按字段分支显示
                if (stateCodeOf(res) !== "200") {
                    setRebuildTip(msgOf(res, "重建请求失败，请稍后重试"), true);
                    return;
                }
                setRebuildTip(res.msg, res.failed === true || res.disabled === true);
                // 三种结论都会改变状态行：成功的计数、失败的原因、未启用的零计数
                loadStatus();
            },
            error: function () {
                setRebuildTip("重建请求失败，请稍后重试", true);
            },
            complete: function () {
                $("#rebuildBtn").prop("disabled", false);
            }
        });
    }

    function setRebuildTip(message, isError) {
        var $tip = $("#rebuildTip");
        $tip.text(message == null ? "" : message);
        if (isError) {
            $tip.removeClass("text-muted").addClass("text-danger");
        } else {
            $tip.removeClass("text-danger").addClass("text-success");
        }
    }

    // ---------------- 工具 ----------------

    /** stateCode 服务端是字符串，但用 String() 归一化，避免将来改成数字时静默失配。 */
    function stateCodeOf(res) {
        return (res && res.stateCode != null) ? String(res.stateCode) : "";
    }

    function msgOf(res, fallback) {
        return (res && res.msg) ? res.msg : fallback;
    }
</script>

</body>
</html>
