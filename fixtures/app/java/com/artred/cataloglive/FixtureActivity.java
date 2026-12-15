package com.artred.cataloglive;

import android.os.Bundle;
import android.util.Log;
import java.io.IOException;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;

public final class FixtureActivity extends MainActivity {
    private int phase;

    @Override void scheduleUpdates() {}
    @Override CatalogRepository createRepository() {
        return new CatalogRepository(this,this::read,null,0);
    }
    @Override public void onCreate(Bundle state) {
        phase = getIntent().getIntExtra("phase",0);
        if (getIntent().getBooleanExtra("reset",false))
            getSharedPreferences("website-limits",MODE_PRIVATE).edit().clear().commit();
        if (phase >= 3) testLimits();
        if (phase == 0 && state == null && getIntent().getBooleanExtra("reset",false)) {
            getSharedPreferences("website-updates",MODE_PRIVATE).edit().clear().commit();
            getSystemService(android.app.NotificationManager.class).cancelAll();
        }
        super.onCreate(state);
        if (phase == 0) new Thread(this::verify).start();
    }
    private void testLimits() {
        var prefs = getSharedPreferences("website-limits", MODE_PRIVATE);
        long now = System.currentTimeMillis();
        if (phase == 8 || phase == 9 || phase == 10) {
            // v0.1.1 had only a deadline. v0.1.2 added an explicit challenge flag.
            var edit = prefs.edit().putLong("pausedUntil", now + 3600000L);
            if (phase != 8) edit.putBoolean("challenge", phase == 9);
            edit.commit();
        }
        RequestLimits.init(this);
        require(!prefs.contains("pausedUntil") && !prefs.contains("challenge"));
        require(RequestLimits.needsVerification() == (phase == 9));
        var products = RequestLimits.Scope.PRODUCTS;
        var news = RequestLimits.Scope.NEWS;
        var media = RequestLimits.Scope.MEDIA;
        if (phase == 3) RequestLimits.rateLimited(products, "120");
        if (phase == 5) RequestLimits.rateLimited(news, "120");
        if (phase == 7) RequestLimits.rateLimited(media, null);
        if (phase == 11) RequestLimits.rateLimited(products, "2");
        if (phase == 13) RequestLimits.rateLimited(products, "Wed, 21 Oct 2037 07:28:00 GMT");
        boolean limitProducts = phase == 3 || phase == 4 || phase == 11 || phase == 13;
        boolean limitNews = phase == 5 || phase == 6;
        assertPaused(products, limitProducts || phase == 9);
        assertPaused(news, limitNews || phase == 9);
        assertPaused(media, phase == 7);
        if (phase == 7) require(prefs.getLong(media.name(), 0) >= now + 60000L);
        if (phase == 13) require(prefs.getLong(products.name(), 0) == 2139722880000L);
        Log.i(PublicSite.LOG, "LIMITS PASS phase=" + phase);
    }

    private void assertPaused(RequestLimits.Scope scope, boolean paused) {
        try {
            RequestLimits.check(scope);
            require(!paused);
        } catch (RequestLimits.Paused expected) {
            require(paused);
        }
    }

    private String file(String name) throws IOException {
        try (var input = getAssets().open("fixtures/"+name+".html")) {
            return Jsoup.parse(input,"UTF-8",PublicSite.ORIGIN).body().html();
        }
    }
    private String item(boolean news,int id) {
        return "<li class=qfy_item_post data-postid="+id+"><div class=post-title><a href='?"+
                (news ? "p="+id+"'>Article " : "product=test"+id+"'>Demo ")+id+"</a></div></li>";
    }
    private Document read(String url) throws IOException {
        boolean news = url.startsWith(CatalogRepository.NEWS_URL) || SiteParser.isNews(url);
        if (phase == 9 || (news ? phase == 5 || phase == 6 : phase == 3 || phase == 4 || phase == 13))
            throw new AssertionError("Attempted website access during pause");
        String html;
        if (url.endsWith("/")) html=file("nav");
        else if (url.contains("page_id=15729")) html=item(true,1)+(phase>=2?item(true,2):"");
        else if (url.contains("page_id=1")) html=item(false,1)+(phase>=1?item(false,2):"");
        else html=file(url.contains("product=")?"product":"article");
        return Jsoup.parse(html,url);
    }
    private void require(boolean pass) {
        if (!pass) throw new AssertionError();
    }
    private void verify() {
        try {
            require(RequestLimits.deadline(" 45 ", 1000) == 46000);
            require(RequestLimits.deadline("Wed, 21 Oct 2015 07:28:00 GMT", 1000) == 1445412480000L);
            require(RequestLimits.deadline("n/a", 1000) == 61000);
            require(RequestLimits.deadline("99999999999999999999", 1000) == 61000);
            require(RequestLimits.deadline("0", 1000) == 2000);
            require(RequestLimits.page(CatalogRepository.NEWS_URL + "&paged=2") == RequestLimits.Scope.NEWS);
            require(RequestLimits.page(PublicSite.ORIGIN + "/?p=2") == RequestLimits.Scope.NEWS);
            require(RequestLimits.page(PublicSite.ORIGIN + "/?product=test2") == RequestLimits.Scope.PRODUCTS);
            String root=PublicSite.ORIGIN+"/";
            require(SiteParser.categories(read(root)).size()==1);
            SiteParser.Pages pages=url -> Jsoup.parse(url.contains("paged=") ? item(false,2) :
                    item(false,1)+item(false,1)+file("next"),url);
            SiteParser.Listing listing=SiteParser.listing(pages,root+"?page_id=1",false);
            require(listing.pages==2 && listing.items.length()==2);
            try {
                SiteParser.listing(url -> pages.read(root),root+"?page_id=1",false);
                throw new AssertionError();
            } catch (IOException expected) {}
            var repo=createRepository();
            var initial=repo.load("catalog",null);
            require(initial.newItems.isEmpty() && initial.warning.isEmpty());
            var failed=new CatalogRepository(this,url -> url.endsWith("/") ? read(url) :
                    Jsoup.parse(file("changed"),url),null,0).load("catalog",null);
            require(!failed.warning.isEmpty() && failed.data.getJSONArray("groups")
                    .getJSONObject(0).getJSONArray("items").length()==1);
            require(SiteParser.product(read(root+"?product=test2")).getJSONArray("specs").length()==3);
            require(!SiteParser.article(read(root+"?p=2")).has("cover"));
            require(!PublicSite.mediaHost(PublicSite.resolve(root,"https://fake.goodq.top/p.jpg")));
            String news = CatalogRepository.NEWS_URL;
            String next = news + "&paged=2&qfyuuid=test";
            String first = item(true,1).replace("<div class=post-title>", "<img src='/thumb.jpg'><div class=post-title>")
                    + "<div class=pagenav><a paged=2 href='"+next+"'>Next</a></div>";
            SiteParser.Listing result=SiteParser.listing(url -> {
                require(news.equals(url));
                return Jsoup.parse(first,url);
            },news,true);
            require(result.items.getJSONObject(0).getString("image").endsWith("/thumb.jpg"));
            require(next.equals(result.next) && result.total==2 && result.pages==1);
            require(CatalogRepository.validKey("news|"+next));
            require(!CatalogRepository.validKey("news|https://example.com/?paged=2"));
            require(SiteParser.listing(url -> Jsoup.parse(item(true,2),url),next,true).next.isEmpty());
            require(repo.load("news",null).data!=null);
            var fresh = new CatalogRepository(this,url -> { throw new AssertionError("Cache miss"); });
            require(fresh.load("news",null).warning.isEmpty());
            Log.i(PublicSite.LOG,"FIXTURES PASS");
        } catch (Throwable error) { Log.e(PublicSite.LOG,"FIXTURES FAIL",error); }
    }
}
