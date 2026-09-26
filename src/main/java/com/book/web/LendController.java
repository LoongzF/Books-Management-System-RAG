package com.book.web;

import com.book.domain.Book;
import com.book.domain.ReaderCard;
import com.book.service.BookService;
import com.book.service.LendService;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.servlet.ModelAndView;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import javax.servlet.http.HttpServletRequest;

@Controller
public class LendController {

    private static final Log log = LogFactory.getLog(LendController.class);

    private LendService lendService;
    @Autowired
    public void setLendService(LendService lendService) {
        this.lendService = lendService;
    }
    private BookService bookService;
    @Autowired
    public void setBookService(BookService bookService) {
        this.bookService = bookService;
    }

    @RequestMapping("/lendbook.html")
    public ModelAndView bookLend(HttpServletRequest request){
        long bookId=Integer.parseInt(request.getParameter("bookId"));
        Book book=bookService.getBook(bookId);
       ModelAndView modelAndView=new ModelAndView("admin_book_lend");
       modelAndView.addObject("book",book);
       return modelAndView;
    }

    @RequestMapping("/lendbookdo.html")
    public String bookLendDo(HttpServletRequest request,RedirectAttributes redirectAttributes,int readerId){
        // 用 Long.parseLong 而不是 Integer.parseInt：bookId 是 BIGINT，
        // 原先 Integer.parseInt 后再赋给 long，遇到超出 int 范围的 id 会直接抛异常。
        long bookId=Long.parseLong(request.getParameter("id"));

        // 业务校验：已在借出的书不能再借。
        // 原先没有任何校验，同一本书可以被反复"借出"，lend_list 里堆出一串重复的未还记录，
        // 而 book_info.state 早就已经是 0 了 —— 管理员看不出哪条才是有效借阅。
        Book book = bookService.getBook(bookId);
        if (book == null) {
            redirectAttributes.addFlashAttribute("error", "借阅失败：图书不存在！");
            return "redirect:/allbooks.html";
        }
        if (book.getState() == 0) {
            redirectAttributes.addFlashAttribute("error", "借阅失败：该图书已被借出！");
            return "redirect:/allbooks.html";
        }

        boolean lendsucc;
        try {
            lendsucc = lendService.bookLend(bookId, readerId);
        } catch (Exception e) {
            // 兜底：借还写两张表，任何约束/连接异常都不该变成整页 500
            log.warn("借阅失败：" + e.getMessage());
            redirectAttributes.addFlashAttribute("error", "图书借阅失败：数据异常，请稍后重试！");
            return "redirect:/allbooks.html";
        }
        if (lendsucc){
            redirectAttributes.addFlashAttribute("succ", "图书借阅成功！");
            return "redirect:/allbooks.html";
        }else {
            // 失败必须是 error + 失败文案：原实现两个分支都写 "图书借阅成功！"，
            // 借书失败时用户看到的却是成功提示，等于没有任何提示。
            redirectAttributes.addFlashAttribute("error", "图书借阅失败！");
            return "redirect:/allbooks.html";
        }


    }

    @RequestMapping("/returnbook.html")
    public String bookReturn(HttpServletRequest request,RedirectAttributes redirectAttributes){
        long bookId=Integer.parseInt(request.getParameter("bookId"));
        boolean retSucc=lendService.bookReturn(bookId);
        if (retSucc){
            redirectAttributes.addFlashAttribute("succ", "图书归还成功！");
            return "redirect:/allbooks.html";
        }
        else {
            redirectAttributes.addFlashAttribute("error", "图书归还失败！");
            return "redirect:/allbooks.html";
        }
    }


    @RequestMapping("/lendlist.html")
    public ModelAndView lendList(){

        ModelAndView modelAndView=new ModelAndView("admin_lend_list");
        modelAndView.addObject("list",lendService.lendList());
        return modelAndView;
    }
    @RequestMapping("/mylend.html")
    public ModelAndView myLend(HttpServletRequest request){
        // 会话守卫：未登录 → 登录页；登的是管理员 → 管理员首页。
        // 原实现直接 readerCard.getReaderId()，会抛 NPE 让整页 500。
        // 详见 ReaderSessionGuard 的说明。
        String redirect = ReaderSessionGuard.redirectIfNotReader(request);
        if (redirect != null) {
            return new ModelAndView("redirect:" + redirect);
        }
        ReaderCard readerCard=(ReaderCard) request.getSession().getAttribute("readercard");
        ModelAndView modelAndView=new ModelAndView("reader_lend_list");
        modelAndView.addObject("list",lendService.myLendList(readerCard.getReaderId()));
        return modelAndView;
    }




}
