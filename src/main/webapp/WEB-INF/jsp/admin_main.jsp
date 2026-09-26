<%--
  Created by IntelliJ IDEA.
  User: 君行天下
  Date: 2017/7/23
  Time: 17:30
  To change this template use File | Settings | File Templates.
--%>
<%@ page contentType="text/html;charset=UTF-8"  %>
<%@taglib prefix="c" uri="http://java.sun.com/jsp/jstl/core" %>
<html>
<head>
    <title>管理主页</title>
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
        /* 管理端首页背景图（原 admin_main.jsp 用的是 <body background="img/281289-106.jpg">）。

           为什么不能继续用 body 的 background 属性：
             界面重构后外层样式表里的 `body.neo` 同时设置了 background-color 与
             background-image（纸张底纹 + 网点网格）。样式表的声明优先于 HTML 的
             background 表现属性，且 body.neo 带类名选择符、比元素选择符更具体，
             所以 background 属性会被整体覆盖 —— 图片"消失"就是这个原因。

           为什么选择符要写到 `body.neo.neo-admin-home`（两个类名）：
             要压过通用皮肤那条 body.neo 规则，必须比它更具体。多挂一个类名即可稳定取胜，
             不必动用 !important（本文件其余地方也刻意不用）。
             这也意味着：**换图只改这一处 URL**，通用皮肤不用动。

           底色/底纹仍然保留在声明里作为兜底：图片没加载出来时页面依然有纸面质感。

           为什么还要限定 [data-appearance="neo"]：
              风格属性由 appearance.js 写在 <html> 上、由 sidebar.jspf 兜底写在
              <body> 上。若这条规则不加限定，它会覆盖掉属性判定、把本页**锁死在
              粗野派风格**下 —— 切到 Notion 后别的页面都变了，只有首页还是米白纸面加大背景图。
              因此必须写成条件规则：这张背景图属于粗野派风格的表现，
              Notion 风格下首页走纯白画布（见 notion-note.css）。 */
        body.neo.neo-admin-home[data-appearance="neo"],
        html[data-appearance="neo"] body.neo.neo-admin-home {
            background-color: var(--neo-paper-deep);
            background-image:
                linear-gradient(color-mix(in srgb, var(--neo-ink) 38%, transparent) 0%,
                                color-mix(in srgb, var(--neo-ink) 16%, transparent) 55%,
                                color-mix(in srgb, var(--neo-ink) 34%, transparent) 100%),
                url('img/281289-106.jpg');
            background-size: cover, cover;
            background-position: center center, center center;
            background-repeat: no-repeat, no-repeat;
            background-attachment: fixed, fixed;
        }

        /* 首页正文留一块空白纸面，保证文字可读；不铺满整屏，好让背景图透出来 */
        body.neo.neo-admin-home .neo-admin-panel {
            max-width: 720px;
            margin: 56px 0 40px;
        }

        #newsa{
            width:500px;
            height: 200px;
            position: fixed;
            left: 35%;
            top:30%;
        }
    </style>

</head>
<body class="neo neo-admin-home">
<%-- 导航栏（本次重构改为左侧竖版侧边栏） --%><%@ include file="/WEB-INF/jspf/sidebar.jspf" %>

<%-- 首页正文：一块半透明白纸，既让背景图透出来，又保证文字可读 --%>
<div class="neo-admin-panel">
    <div class="panel panel-default">
        <div class="panel-heading">
            <h3 class="panel-title">管理控制台</h3>
        </div>
        <div class="panel-body">
            <p style="margin:0 0 16px">
                欢迎回来，<strong>${admin.adminId}</strong>。
                左侧栏可进入图书、读者、流通与智能问答各模块。
            </p>
            <c:if test="${not empty totalBooks}">
                <div class="neo-strip" style="margin-bottom:0">
                    <div>
                        <span>馆藏总量</span>
                        <strong>${totalBooks}</strong>
                    </div>
                    <div>
                        <span>在馆可借</span>
                        <strong>${onShelfBooks}</strong>
                    </div>
                    <div>
                        <span>已借出</span>
                        <strong>${lentOutBooks}</strong>
                    </div>
                </div>
            </c:if>
        </div>
    </div>
</div>

<!-- 模态框（Modal） -->
<div class="modal fade" id="myModal" tabindex="-1" role="dialog" aria-labelledby="myModalLabel" aria-hidden="true">
    <div class="modal-dialog">
        <div class="modal-content">
            <div class="modal-header">
                <button type="button" class="close" data-dismiss="modal" aria-hidden="true">
                    &times;
                </button>
                <h4 class="modal-title" id="myModalLabel">
                    温馨提示
                </h4>
            </div>
            <div class="modal-body">
                使用结束后请安全退出。
            </div>
            <div class="modal-footer">
                <button type="button" class="btn btn-primary" data-dismiss="modal">知道了
                </button>
            </div>
        </div><!-- /.modal-content -->
    </div><!-- /.modal -->
</div>
<c:if test="${!empty login}">
    <script>
        $(function () {
            $("#myModal").modal({
                show: true
            })
        })
    </script>
</c:if>

</body>
</html>
