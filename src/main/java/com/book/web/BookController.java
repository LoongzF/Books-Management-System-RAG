package com.book.web;

import com.book.domain.Book;
import com.book.service.BookService;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.servlet.ModelAndView;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpSession;
import java.util.ArrayList;
import java.util.List;

@Controller
public class BookController {

    private static final Log log = LogFactory.getLog(BookController.class);

    private BookService bookService;

    @Autowired
    public void setBookService(BookService bookService) {
        this.bookService = bookService;
    }

    @RequestMapping("/querybook.html")
    public ModelAndView queryBookDo(HttpServletRequest request,String searchWord){
        boolean exist=bookService.matchBook(searchWord);
        if (exist){
            ArrayList<Book> books = bookService.queryBook(searchWord);
            ModelAndView modelAndView = new ModelAndView("admin_books");
            modelAndView.addObject("books",books);
            return modelAndView;
        }
        else{
            return new ModelAndView("admin_books","error","没有匹配的图书");
        }
    }
    @RequestMapping("/reader_querybook.html")
    public ModelAndView readerQueryBook(){
        // 读者查询页。搜索框的位置由 JSP 按「有没有发生过检索」决定：
        // 从没查过就竖直居中（空白页里一个孤零零的搜索框更好看），
        // 一旦有结果/有历史，就让位到顶部，把空间留给结果表。
        // 判据 newQuery == false 一并覆盖"搜了但没匹配到"（那次请求带 error 闪现属性
        // 且不会写历史）—— 否则失败一次搜索后搜索框会跳回页面中央。
        ModelAndView modelAndView = new ModelAndView("reader_book_query");
        // 空串而不是 null：null 会被 Spring 当成"没设过"而丢弃，
        // JSP 的 ${empty newQuery} 就分不清"空串"与"根本没这个属性"。
        modelAndView.addObject("newQuery", "");
        return modelAndView;
    }
    @RequestMapping("/reader_querybook_do.html")
    public String readerQueryBookDo(HttpServletRequest request,String searchWord,RedirectAttributes redirectAttributes){
        boolean exist=bookService.matchBook(searchWord);
        // 无论有没有匹配到，都把这轮关键词记进 session 历史 —— 它记录的是"查过什么"，
        // 不是"查到过什么"，所以空结果的词同样值得留下（下次可以点它重搜）。
        rememberQuery(request, searchWord);
        if (exist){
            ArrayList<Book> books = bookService.queryBook(searchWord);
            redirectAttributes.addFlashAttribute("books", books);
            // 显式声明"这是一次已完成的检索"：读者页据此把搜索框让到顶部。
            // 只在有结果时打这个标记，所以"搜了但没匹配到"时搜索框仍留在居中位
            // （那种情形页面只有一条错误提示，居中反而更稳当）。
            redirectAttributes.addFlashAttribute("newQuery", "no");
            return "redirect:/reader_querybook.html";
        }
        else{
            redirectAttributes.addFlashAttribute("error", "没有匹配的图书！");
            return "redirect:/reader_querybook.html";
        }

    }

    /** 查询历史在 session 里的键名。 */
    private static final String SESSION_QUERY_HISTORY = "readerQueryHistory";

    /** 历史条数上限：够用即可，避免 session 无限增长。 */
    private static final int QUERY_HISTORY_MAX = 8;

    /**
     * 把本轮关键词记入 session 历史：去重后置顶，超出上限截断。
     *
     * <p>刻意**不**去数据库建表 —— 这是纯展示用的会话级痕迹，随会话消失即可，
     * 为它加一张表和一套 DAO 不成比例。代价是换浏览器/重新登录后历史为空。
     */
    @SuppressWarnings("unchecked")
    private void rememberQuery(HttpServletRequest request, String searchWord) {
        if (searchWord == null || searchWord.trim().isEmpty()) {
            return;
        }
        String word = searchWord.trim();
        HttpSession session = request.getSession();
        List<String> history = (List<String>) session.getAttribute(SESSION_QUERY_HISTORY);
        if (history == null) {
            history = new ArrayList<String>();
        }
        // 去重后置顶：同一个词反复查不会在历史里堆成一排
        history.remove(word);
        history.add(0, word);
        if (history.size() > QUERY_HISTORY_MAX) {
            history = new ArrayList<String>(history.subList(0, QUERY_HISTORY_MAX));
        }
        session.setAttribute(SESSION_QUERY_HISTORY, history);
    }

    @RequestMapping("/allbooks.html")
    public ModelAndView allBook(){
        ArrayList<Book> books=bookService.getAllBooks();
        ModelAndView modelAndView=new ModelAndView("admin_books");
        modelAndView.addObject("books",books);
        return modelAndView;
    }
    @RequestMapping("/deletebook.html")
    public String deleteBook(HttpServletRequest request,RedirectAttributes redirectAttributes){
        long bookId=Integer.parseInt(request.getParameter("bookId"));
        int res=bookService.deleteBook(bookId);

        if (res==1){
            redirectAttributes.addFlashAttribute("succ", "图书删除成功！");
            return "redirect:/allbooks.html";
        }else {
            redirectAttributes.addFlashAttribute("error", "图书删除失败！");
            return "redirect:/allbooks.html";
        }
    }

    @RequestMapping("/book_add.html")
    public ModelAndView addBook(HttpServletRequest request){

            return new ModelAndView("admin_book_add");

    }

    @RequestMapping("/book_add_do.html")
    public String addBookDo(BookAddCommand bookAddCommand,RedirectAttributes redirectAttributes){
        // 输入校验：book_info.name 是 varchar(50)，超长会被 MySQL 以
        // "Data too long for column 'name'" 拒绝。原先没有任何校验、也没有 catch，
        // 那会直接冒泡成整页 500 —— 用户既没添加成功、也看不到任何原因。
        String name = bookAddCommand.getName();
        if (name == null || name.trim().isEmpty()) {
            redirectAttributes.addFlashAttribute("error", "图书添加失败：书名不能为空！");
            return "redirect:/allbooks.html";
        }
        if (name.trim().length() > 50) {
            redirectAttributes.addFlashAttribute("error",
                    "图书添加失败：书名最长 50 个字符（当前 " + name.trim().length() + " 个）！");
            return "redirect:/allbooks.html";
        }

        Book book=new Book();
        book.setBookId(0);
        book.setPrice(bookAddCommand.getPrice());
        book.setState(bookAddCommand.getState());
        book.setPublish(bookAddCommand.getPublish());
        book.setPubdate(bookAddCommand.getPubdate());
        book.setName(bookAddCommand.getName());
        book.setIsbn(bookAddCommand.getIsbn());
        book.setClassId(bookAddCommand.getClassId());
        book.setAuthor(bookAddCommand.getAuthor());
        book.setIntroduction(bookAddCommand.getIntroduction());
        book.setPressmark(bookAddCommand.getPressmark());
        book.setLanguage(bookAddCommand.getLanguage());


        boolean succ;
        try {
            succ = bookService.addBook(book);
        } catch (Exception e) {
            // 兜底：其它约束（ISBN 超长、日期格式异常等）同样不该变成 500。
            // 只记一行摘要，不把整个 SQL 与驱动栈带给用户。
            log.warn("新增图书失败：" + e.getMessage());
            redirectAttributes.addFlashAttribute("error", "图书添加失败：数据不符合要求，请检查后重试！");
            return "redirect:/allbooks.html";
        }
        ArrayList<Book> books=bookService.getAllBooks();
        if (succ){
            redirectAttributes.addFlashAttribute("succ", "图书添加成功！");
            return "redirect:/allbooks.html";
        }
        else {
            // 键名必须是 error：原先写成 succ，失败消息会被当成成功消息渲染成绿色提示条
            redirectAttributes.addFlashAttribute("error", "图书添加失败！");
            return "redirect:/allbooks.html";
        }
    }

    @RequestMapping("/updatebook.html")
    public ModelAndView bookEdit(HttpServletRequest request){
        long bookId=Integer.parseInt(request.getParameter("bookId"));
        Book book=bookService.getBook(bookId);
        ModelAndView modelAndView=new ModelAndView("admin_book_edit");
        modelAndView.addObject("detail",book);
        return modelAndView;
    }

    @RequestMapping("/book_edit_do.html")
    public String bookEditDo(HttpServletRequest request,BookAddCommand bookAddCommand,RedirectAttributes redirectAttributes){
        long bookId=Integer.parseInt( request.getParameter("id"));
        Book book=new Book();
        book.setBookId(bookId);
        book.setPrice(bookAddCommand.getPrice());
        book.setState(bookAddCommand.getState());
        book.setPublish(bookAddCommand.getPublish());
        book.setPubdate(bookAddCommand.getPubdate());
        book.setName(bookAddCommand.getName());
        book.setIsbn(bookAddCommand.getIsbn());
        book.setClassId(bookAddCommand.getClassId());
        book.setAuthor(bookAddCommand.getAuthor());
        book.setIntroduction(bookAddCommand.getIntroduction());
        book.setPressmark(bookAddCommand.getPressmark());
        book.setLanguage(bookAddCommand.getLanguage());


        boolean succ=bookService.editBook(book);
        if (succ){
            redirectAttributes.addFlashAttribute("succ", "图书修改成功！");
            return "redirect:/allbooks.html";
        }
        else {
            redirectAttributes.addFlashAttribute("error", "图书修改失败！");
            return "redirect:/allbooks.html";
        }
    }


    @RequestMapping("/bookdetail.html")
    public ModelAndView bookDetail(HttpServletRequest request){
        long bookId=Integer.parseInt(request.getParameter("bookId"));
        Book book=bookService.getBook(bookId);
        ModelAndView modelAndView=new ModelAndView("admin_book_detail");
        modelAndView.addObject("detail",book);
        return modelAndView;
    }



    @RequestMapping("/readerbookdetail.html")
    public ModelAndView readerBookDetail(HttpServletRequest request){
        long bookId=Integer.parseInt(request.getParameter("bookId"));
        Book book=bookService.getBook(bookId);
        ModelAndView modelAndView=new ModelAndView("reader_book_detail");
        modelAndView.addObject("detail",book);
        return modelAndView;
    }



}
