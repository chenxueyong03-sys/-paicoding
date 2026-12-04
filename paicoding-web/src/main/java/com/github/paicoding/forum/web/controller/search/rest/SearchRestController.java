package com.github.paicoding.forum.web.controller.search.rest;

import com.github.paicoding.forum.api.model.vo.PageListVo;
import com.github.paicoding.forum.api.model.vo.PageParam;
import com.github.paicoding.forum.api.model.vo.ResVo;
import com.github.paicoding.forum.api.model.vo.article.dto.ArticleDTO;
import com.github.paicoding.forum.api.model.vo.article.dto.SimpleArticleDTO;
import com.github.paicoding.forum.service.article.service.ArticleReadService;
import com.github.paicoding.forum.web.controller.search.vo.SearchArticleVo;
import com.github.paicoding.forum.web.global.BaseViewController;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 推荐服务接口
 *
 * @author XuYifei
 * @date 2024-07-12
 */
@RequestMapping(path = "search/api")
@RestController
public class SearchRestController extends BaseViewController {

    @Autowired
    private ArticleReadService articleReadService;

    /**
     * 根据关键词给出搜索下拉框
     *
     * @param key
     */
    @GetMapping(path = "hint")
    public ResVo<SearchArticleVo> recommend(@RequestParam(name = "key", required = false) String key) {List<SimpleArticleDTO> list = articleReadService.querySimpleArticleBySearchKey(key);
        SearchArticleVo vo = new SearchArticleVo();
        vo.setKey(key);
        vo.setItems(list);
        return ResVo.ok(vo);
    }


    /**
     * 完整搜索：ES 开启时按相关度排序，关闭时自动回退 MySQL LIKE。
     *
     * @param key  搜索关键词
     * @param page 页码，从 1 开始
     * @param size 每页大小
     */
    @GetMapping(path = "list")
    public ResVo<PageListVo<ArticleDTO>> searchList(@RequestParam(name = "key", required = false) String key,
                                                    @RequestParam(name = "page", required = false) Long page,
                                                    @RequestParam(name = "size", required = false) Long size) {
        PageParam pageParam = buildPageParam(page == null ? PageParam.DEFAULT_PAGE_NUM : page, size);
        return ResVo.ok(articleReadService.queryArticlesBySearchKey(key, pageParam));
    }
}
