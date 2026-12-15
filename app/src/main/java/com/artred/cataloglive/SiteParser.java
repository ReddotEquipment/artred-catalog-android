package com.artred.cataloglive;

import java.io.IOException;
import java.util.*;
import org.json.*;
import org.jsoup.nodes.*;

final class SiteParser {
    interface Pages { Document read(String url) throws IOException; }
    static final class Listing {
        final JSONArray items = new JSONArray();
        int pages, total;
        String next = "";
    }

    static boolean isProduct(String url) {
        return url.startsWith(PublicSite.ORIGIN + "/?product=")
                && url.substring(PublicSite.ORIGIN.length()).matches("/\\?product=[a-zA-Z0-9_%.-]+");
    }
    static boolean isNews(String url) {
        return url.startsWith(PublicSite.ORIGIN + "/?p=")
                && url.substring(PublicSite.ORIGIN.length()).matches("/\\?p=\\d+");
    }

    static LinkedHashMap<String,String> categories(Document doc) throws IOException {
        LinkedHashMap<String,String> result = new LinkedHashMap<>();
        for (Element link : doc.select("li > a")) {
            if (!link.text().equalsIgnoreCase("products")) continue;
            for (Element a : link.parent().select("ul.sub-nav a[href]")) {
                String url = PublicSite.contentUrl(doc.location(), a.attr("href"));
                if (!url.startsWith(PublicSite.ORIGIN + "/?page_id=") || a.text().isEmpty()) continue;
                StringBuilder label = new StringBuilder();
                for (String word : a.text().split("\\s+")) {
                    if (label.length()>0) label.append(' ');
                    label.append(word.charAt(0)).append(word.substring(1).toLowerCase(Locale.US));
                }
                result.put(url.substring(PublicSite.ORIGIN.length()), label.toString());
            }
        }
        if (result.isEmpty()) throw PublicSite.invalid(doc.location(), "Missing product navigation");
        return result;
    }

    private static String text(Element parent, String selector) {
        Element e = parent.selectFirst(selector);
        return e == null ? "" : e.text();
    }

    static Listing listing(Pages source, String start, boolean news) throws IOException, JSONException {
        Listing list = new Listing();
        Set<String> ids = new HashSet<>(), visited = new HashSet<>();
        String url = start;
        if (news && start.contains("&paged=")) {
            int requested = Integer.parseInt(start.split("&paged=")[1].split("&")[0]);
            if (requested<2 || requested>100) throw PublicSite.invalid(start,"Invalid news page");
            list.pages=requested-1;
        }
        int last = list.pages+1;
        while (url != null) {
            if (!visited.add(url) || ++list.pages > 100) throw PublicSite.invalid(url, "Pagination loop");
            Document doc = source.read(url);
            int before = ids.size();
            for (Element card : doc.select(".qfy_item_post")) {
                Element link = card.selectFirst(".post-title a[href]");
                if (link == null || link.text().isEmpty()) throw PublicSite.invalid(url, "Missing title");
                String target = PublicSite.contentUrl(url, link.attr("href"));
                if (!(news ? isNews(target) : isProduct(target))) throw PublicSite.invalid(url, "Invalid item");
                String post = card.attr("data-postid");
                String id = !news && post.matches("\\d+") ? "p" + post : target;
                if (!ids.add(id)) continue;
                Element img = card.selectFirst("img[src]");
                String image = img == null ? "" : PublicSite.mediaUrl(url, img.attr("src"));
                list.items.put(new JSONObject().put("id",id).put("url",target).put("image",image)
                        .put(news ? "title" : "model",link.text()).put("subtitle", text(card,".subtitle")));
            }
            if (before == ids.size()) {
                if (!news && list.pages == 1 && doc.text().contains("There are no eligible results.")) return list;
                throw PublicSite.invalid(url, "Empty or repeated page");
            }
            String next = null;
            for (Element a : doc.select(".pagenav a[paged]")) {
                String n = a.attr("paged");
                if (!n.matches("\\d{1,6}")) throw PublicSite.invalid(url,"Invalid page number");
                int page = Integer.parseInt(n);
                last = Math.max(last,page);
                if (page != list.pages + 1) continue;
                String candidate = PublicSite.pageUrl(url,a.attr("href"));
                if (candidate.startsWith((news ? CatalogRepository.NEWS_URL : start) + "&") && candidate.matches(".*[&]paged="+page+"(&.*)?"))
                    next = candidate;
            }
            if (list.pages < last && next == null) throw PublicSite.invalid(url,"Missing next page");
            if (news) {
                list.total=last;
                list.next=next==null ? "" : next;
                break;
            }
            url = next;
        }
        return list;
    }

    static JSONObject product(Document doc) throws IOException, JSONException {
        String url = doc.location();
        String model = text(doc,".product_title");
        Element desc = doc.selectFirst(".summary .description");
        Set<String> photos = new LinkedHashSet<>();
        for (Element a : doc.select(".images .thumbnails a")) {
            String src = PublicSite.mediaUrl(url,a.attr("src-img"));
            if (src.isEmpty()) src = PublicSite.mediaUrl(url,a.attr("data-product-src"));
            if (!src.isEmpty()) photos.add(src);
        }
        if (photos.isEmpty()) for (Element img : doc.select(".main-image img")) {
            String src = PublicSite.mediaUrl(url,img.attr("src"));
            if (!src.isEmpty()) photos.add(src);
        }
        if (model.isEmpty() || photos.isEmpty() || desc == null || desc.text().isEmpty())
            throw PublicSite.invalid(url,"Incomplete product");
        JSONArray specs = new JSONArray(), details = new JSONArray(), colors = new JSONArray(), pdfs = new JSONArray();
        for (String line : desc.wholeText().split("[\\r\\n]+")) {
            line = line.replace('\u00a0',' ').trim().replaceAll("\\s+"," ");
            if (line.isEmpty()) continue;
            String[] pair = line.split("[:：]",2);
            specs.put(new JSONArray().put(pair.length == 2 ? pair[0].trim() : "").put(pair[pair.length-1].trim()));
        }
        Element variations = doc.selectFirst("[data-product_variations]");
        if (variations != null && variations.attr("data-product_variations").startsWith("[")) {
            JSONArray rows = new JSONArray(variations.attr("data-product_variations"));
            Set<String> images = new HashSet<>();
            for (int i=0; i<rows.length(); i++) {
                JSONObject v = rows.getJSONObject(i);
                JSONObject attrs = v.optJSONObject("attributes");
                String color = attrs == null ? "" : attrs.optString("attribute_colour");
                String src = PublicSite.mediaUrl(url,v.optString("image_link"));
                if (color.matches("[a-zA-Z -]+") && !src.isEmpty() && images.add(src)) {
                    photos.add(src);
                    colors.put(new JSONArray().put(color).put(src));
                }
            }
        }
        for (Element img : doc.select(".content-wrapper .qfy-text img")) {
            String src = PublicSite.mediaUrl(url,img.attr("src"));
            if (!src.isEmpty()) details.put(src);
        }
        for (Element link : doc.select(".product a[href], .content-wrapper .qfy-text a[href]")) {
            String src = PublicSite.mediaUrl(url,link.attr("href"));
            String path = src.split("\\?",2)[0].toLowerCase(Locale.US);
            if (path.endsWith(".pdf") && (link.text()+" "+path.substring(path.lastIndexOf('/')+1))
                    .toLowerCase(Locale.US).matches(".*(?<![a-z0-9])"+java.util.regex.Pattern.quote(model.toLowerCase(Locale.US))+"(?![a-z0-9]).*"))
                pdfs.put(src);
        }
        return new JSONObject().put("model",model).put("title",text(doc,".product_subtitle"))
                .put("photos",new JSONArray(photos)).put("specs",specs).put("details",details)
                .put("colors",colors.length()>1 ? colors : new JSONArray()).put("pdfs",pdfs);
    }

    static JSONObject article(Document doc) throws JSONException, IOException {
        String title = text(doc,"h2.qfy_title");
        JSONArray body = new JSONArray();
        JSONObject result = new JSONObject().put("title",title).put("body",body);
        Set<String> seen = new HashSet<>();
        for (Element el : doc.select(".content-wrapper .qfy-text, .content-wrapper .qfy_image")) {
            for (String line : el.wholeText().split("[\\r\\n]+")) {
                line = line.replace('\u00a0',' ').trim();
                if (!line.isEmpty() && seen.add(line)) body.put(new JSONArray().put("text").put(line));
            }
            for (Element img : el.select("img[src]")) {
                if (img.attr("width").matches("[0-9]|[1-3][0-9]")) continue;
                String src = PublicSite.mediaUrl(doc.location(),img.attr("src"));
                if (src.isEmpty() || !seen.add(src)) continue;
                JSONArray block = new JSONArray().put("image").put(src);
                if (!result.has("cover")) result.put("cover",block);
                else body.put(block);
            }
        }
        if (title.isEmpty() || (!result.has("cover") && body.length()==0))
            throw PublicSite.invalid(doc.location(),"Missing article");
        return result;
    }
}
