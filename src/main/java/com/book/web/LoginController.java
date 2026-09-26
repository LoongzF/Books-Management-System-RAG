package com.book.web;

import com.book.domain.Admin;
import com.book.domain.Book;
import com.book.domain.ReaderCard;
import com.book.domain.ReaderInfo;
import com.book.service.BookService;
import com.book.service.LoginService;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.servlet.ModelAndView;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.util.ArrayList;
import java.util.HashMap;

//标注为一个Spring mvc的Controller
@Controller
public class LoginController {

    private static final Log log = LogFactory.getLog(LoginController.class);

    private LoginService loginService;

    /**
     * 读者首页要展示馆藏概览，因此这里需要一个图书服务。
     *
     * <p>用可选 setter（{@code required = false}）而非必需依赖：本控制器同时负责登录、
     * 登出、404 兜底等**基础功能**，不该因为图书服务装配不上就整个起不来 ——
     * 与 {@code AdminContextBuilder.setBookStateProvider} 同一fail-soft 约定。
     * 取不到时首页退化为不显示馆藏统计，页面其余部分照常。
     */
    private BookService bookService;


    @Autowired
    public void setLoginService(LoginService loginService) {
        this.loginService = loginService;
    }

    @Autowired(required = false)
    public void setBookService(BookService bookService) {
        this.bookService = bookService;
    }

    //负责处理login.html请求
    @RequestMapping(value = {"/","/login.html"})
    public String toLogin(HttpServletRequest request){
        request.getSession().invalidate();
        return "index";
    }
    @RequestMapping("/logout.html")
    public String logout(HttpServletRequest request) {
        request.getSession().invalidate();
        return "redirect:/login.html";
    }


    //负责处理loginCheck.html请求
    //请求参数会根据参数名称默认契约自动绑定到相应方法的入参中
    //同一浏览器可以先后登两端，但**任何时候只认最后登的那一端**：两个分支都必须清掉对端的门票。
    //否则会话里会同时存在 "admin" 与 "readercard"，而 RAG 的权限闸门
    //（AbstractRagController#checkAccess）只检查"本端门票是否存在"—— 先登读者再登管理员，
    //读者那一侧的门票仍在，读者就能拿到 /api/rag/admin/* 的馆藏状态（spec §6.3 要求物理上取不到）。
    //失败分支刻意不清门票：一次登录失败不该把用户已有的会话踢下线。
    @RequestMapping(value = "/api/loginCheck", method = RequestMethod.POST)
    public @ResponseBody Object loginCheck(HttpServletRequest request){
        int id=Integer.parseInt(request.getParameter("id"));
        String passwd = request.getParameter("passwd");
                boolean isReader = loginService.hasMatchReader(id, passwd);
                boolean isAdmin = loginService.hasMatchAdmin(id, passwd);
        HashMap<String, String> res = new HashMap<String, String>();
                if (isAdmin==false&&isReader==false) {
                    res.put("stateCode", "0");
                    res.put("msg","账号或密码错误！");
                } else if(isAdmin){
                    Admin admin=new Admin();
                    admin.setAdminId(id);
                    admin.setPassword(passwd);
                    request.getSession().setAttribute("admin",admin);
                    request.getSession().removeAttribute("readercard");
                    res.put("stateCode", "1");
                    res.put("msg","管理员登陆成功！");
                }else {
                    ReaderCard readerCard = loginService.findReaderCardByUserId(id);
                    request.getSession().setAttribute("readercard", readerCard);
                    request.getSession().removeAttribute("admin");
                    res.put("stateCode", "2");
                    res.put("msg","读者登陆成功！");
                }
        return res;
    };
    @RequestMapping("/admin_main.html")
    public ModelAndView toAdminMain(HttpServletResponse response) {

        ModelAndView modelAndView = new ModelAndView("admin_main");
        // 管理端首页原本也只有一张背景图、没有任何正文。这里补上馆藏概览。
        // 与 toReaderMain 同构：bookService 是可选依赖，为 null 时首页照常渲染，只是不显示统计。
        if (bookService != null) {
            try {
                ArrayList<Book> books = bookService.getAllBooks();
                int onShelf = 0;
                int lentOut = 0;
                if (books != null) {
                    for (Book book : books) {
                        if (book.getState() == 1) {
                            onShelf++;
                        } else {
                            lentOut++;
                        }
                    }
                }
                modelAndView.addObject("totalBooks", books == null ? 0 : books.size());
                modelAndView.addObject("onShelfBooks", onShelf);
                modelAndView.addObject("lentOutBooks", lentOut);
            } catch (Exception e) {
                // 同 toReaderMain：统计失败不该让首页打不开
                log.warn("管理端首页读取馆藏概览失败，本次不展示统计：" + e.getMessage());
            }
        }
        return modelAndView;
    }


    @RequestMapping("/reader_main.html")
    public ModelAndView toReaderMain(HttpServletResponse response) {

        ModelAndView modelAndView = new ModelAndView("reader_main");
        // 首页原本是一片空白（JSP 里只有导航，没有任何内容）。这里补上馆藏概览，
        // 让读者一进来就知道馆里有什么、能不能借。
        // bookService 是可选依赖：为 null 时首页仍可渲染，只是不显示统计。
        if (bookService != null) {
            try {
                ArrayList<Book> books = bookService.getAllBooks();
                int onShelf = 0;
                int lentOut = 0;
                if (books != null) {
                    for (Book book : books) {
                        if (book.getState() == 1) {
                            onShelf++;
                        } else {
                            lentOut++;
                        }
                    }
                    modelAndView.addObject("recentBooks", books.subList(0, Math.min(6, books.size())));
                }
                modelAndView.addObject("totalBooks", books == null ? 0 : books.size());
                modelAndView.addObject("onShelfBooks", onShelf);
                modelAndView.addObject("lentOutBooks", lentOut);
            } catch (Exception e) {
                // 首页统计失败不该让首页打不开：记录后按"无统计"渲染
                log.warn("读者首页读取馆藏概览失败，本次不展示统计：" + e.getMessage());
            }
        }
        return modelAndView;
    }

    // RAG 问答页。每个页面在这里各占一条映射，与上面两个 *_main.html 同构。
    // 不加这两条的话，请求会落到本类末尾的 "*" catch-all 上渲染出 404 页 —— JSP 文件存在也访问不到
    // （实测：/admin_rag.html 返回 404 页 HTTP 200）。这两个页面只负责渲染，
    // 权限闸门在 /api/rag/* 的接口层（AbstractRagController#checkAccess）。
    @RequestMapping("/admin_rag.html")
    public ModelAndView toAdminRag() {

        return new ModelAndView("admin_rag");
    }

    @RequestMapping("/reader_rag.html")
    public ModelAndView toReaderRag() {

        return new ModelAndView("reader_rag");
    }



    @RequestMapping("/admin_repasswd.html")
    public ModelAndView reAdminPasswd() {

        return new ModelAndView("admin_repasswd");
    }

    @RequestMapping("/admin_repasswd_do")
    public String reAdminPasswdDo(HttpServletRequest request,String oldPasswd,String newPasswd,String reNewPasswd,RedirectAttributes redirectAttributes ) {

        Admin admin=(Admin) request.getSession().getAttribute("admin");
        int id=admin.getAdminId();
        String passwd=loginService.getAdminPasswd(id);

        if(passwd.equals(oldPasswd)){
            boolean succ=loginService.adminRePasswd(id,newPasswd);
            if (succ){

                redirectAttributes.addFlashAttribute("succ", "密码修改成功！");
                return "redirect:/admin_repasswd.html";
            }
            else {
                redirectAttributes.addFlashAttribute("error", "密码修改失败！");
                return "redirect:/admin_repasswd.html";
            }
        }else {
            redirectAttributes.addFlashAttribute("error", "旧密码错误！");
            return "redirect:/admin_repasswd.html";
        }
    };

    //配置404页面
     @RequestMapping("*")
     public String notFind(){
     return "404";
       }


}