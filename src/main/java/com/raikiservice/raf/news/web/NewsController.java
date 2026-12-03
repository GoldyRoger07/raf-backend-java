package com.raikiservice.raf.news.web;

import com.raikiservice.raf.common.i18n.MessageTranslator;
import com.raikiservice.raf.news.service.NewsService;
import com.raikiservice.raf.news.web.dto.NewsDtos.NewsItem;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/news")
@RequiredArgsConstructor
@Tag(name = "Actualites")
public class NewsController {

    private final NewsService newsService;
    private final MessageTranslator translator;

    @GetMapping
    @Operation(summary = "Fil d'actualite du joueur : publiees, epinglees d'abord")
    public Page<NewsItem> feed(@PageableDefault(size = 10) Pageable pageable, HttpServletRequest request) {
        // Seuls les messages automatiques (chasse aux cles) sont au catalogue ; le reste est inchange.
        return newsService.feed(pageable).map(item -> new NewsItem(item.id(),
                translator.translate(item.title(), request), translator.translate(item.body(), request),
                item.imageUrl(), item.pinned(), item.publishedAt()));
    }
}
