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
        if (phase==3) {
            PublicSite.init(this);
            try { PublicSite.pause(); } catch (PublicSite.Paused expected) {}
        }
        if (phase == 0 && state == null && getIntent().getBooleanExtra("reset",false)) {
            getSharedPreferences("website-updates",MODE_PRIVATE).edit().clear().commit();
            getSystemService(android.app.NotificationManager.class).cancelAll();
        }
        super.onCreate(state);
        if (phase == 0) new Thread(this::verify).start();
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
        if (phase>=3) throw new AssertionError("Attempted website access during pause");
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
