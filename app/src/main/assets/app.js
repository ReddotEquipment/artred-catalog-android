"use strict";

const screen = document.querySelector("#screen");
const nav = document.querySelector("#tabs");
const announcement = document.querySelector("#announcement");
const contactDialog = document.querySelector("#contact-dialog");
const tabs = { home: "Home", products: "Catalog", saved: "Saved", news: "News", company: "Company" };
const email = "info@artredclean.com";
let newsPageIndex = 0;
const newsKeys = ["news"];
function newsKey() { return newsKeys[newsPageIndex]; }
const states = new Map();
const productById = new Map();
const newsById = new Map();
const photoPositions = new Map();
let productOrigin = "products";
let newsOrigin = "news";
let category = "";
let query = "";
let groups = [];
let saved = new Map();
let imageRevision = 0;
const notificationItems = new Map();

try {
  const records = JSON.parse(window.ArtredAndroid.saved());
  if (Array.isArray(records)) saved = new Map(records.filter(item => item && item.id && item.url)
    .map(item => [item.id, item]));
} catch {
  announcement.textContent = "Saved models could not be read.";
}
const shapes = {
  products: '<rect x="3" y="3" width="7" height="7"/><rect x="14" y="3" width="7" height="7"/><rect x="3" y="14" width="7" height="7"/><rect x="14" y="14" width="7" height="7"/>',
  news: '<rect x="4" y="3" width="16" height="18"/><path d="M8 8h8m-8 4h8m-8 4h5"/>',
  saved: '<path d="M6 3h12v18l-6-4-6 4z"/>',
  company: '<path d="M3 21h18M5 21V5l10-2v18m4 0V10h-4M8 9h4m-4 4h4m-4 4h4"/>',
  home: '<path d="M3 10 12 3l9 7v11h-7v-7h-4v7H3Z"/>',
  search: '<circle cx="10.5" cy="10.5" r="5.5"/><path d="m15 15 5 5"/>',
  arrow: '<path d="M4 12h15m-6-6 6 6-6 6"/>',
  back: '<path d="M20 12H5m6 6-6-6 6-6"/>',
  pdf: '<path d="M13 3H4v18h16V10zm0 0v7h7M8 15h8m-8 3h5"/>',
  mail: '<rect x="3" y="5" width="18" height="14"/><path d="m4 7 8 6 8-6"/>',
  video: '<rect x="3" y="3" width="18" height="18"/><path d="m10 8 6 4-6 4z"/>'
};

function icon(name, size = 20) {
  return '<svg width="' + size + '" height="' + size + '" viewBox="0 0 24 24" aria-hidden="true" ' +
    'fill="none" stroke="currentColor" stroke-width="1.8">' +
    shapes[name] + "</svg>";
}

function text(value) {
  return String(value).replace(/[&<>"']/g, char =>
    ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" })[char]);
}


function route() {
  const [page, encoded = ""] = location.hash.substring(1).split("/");
  try {
    if (page === "product" || page === "news") return { page, id: decodeURIComponent(encoded) };
  } catch {
    return { page: "products", id: "" };
  }
  return { page: page === "updates" || Object.prototype.hasOwnProperty.call(tabs, page) ? page : "home", id: "" };
}

function state(key) {
  return states.get(key) || {};
}

function getProduct(id) {
  return productById.get(id) || saved.get(id) || notified("product", id);
}

function getArticle(id) {
  return newsById.get(id) || notified("news", id);
}

function notified(page, id) {
  return notificationItems.get(page + ":" + id);
}

function takeNotification() {
  const pending = window.ArtredAndroid.takeNotification();
  if (!pending) return false;
  const target = JSON.parse(pending);
  const items = target.page === "updates" ? target.items : [target];
  notificationItems.clear();
  for (const item of items) notificationItems.set(item.page + ":" + item.id, item);
  if (target.page === "product") productOrigin = "products";
  if (target.page === "news") newsOrigin = "news";
  location.hash = target.page === "updates" ? "updates" : target.page + "/" + encodeURIComponent(target.id);
  return true;
}

function stateKey(path) {
  if (path.page === "home" || path.page === "products") return "catalog";

  if (path.page === "product") {
    const product = getProduct(path.id);
    return product ? "product|" + product.url : "catalog";
  }
  if (path.page === "news") {
    const article = getArticle(path.id);
    return article ? "article|" + article.url : newsKey();
  }
  return "";
}

function request(key) {
  if (!key || state(key).loading) return;
  states.set(key, { ...state(key), loading: true, error: "" });
  window.ArtredAndroid.read(key);
}

function loadRoute(forceDetail = false) {
  const key = stateKey(route());
  if (key && (!states.has(key) || (forceDetail && key.includes("|")))) request(key);
}

function saveLocally() {
  try {
    if (!window.ArtredAndroid.save(JSON.stringify([...saved.values()]))) {
      announcement.textContent = "Saved models could not be stored on this device.";
    }
  } catch {
    announcement.textContent = "Saved models could not be stored on this device.";
  }
}

function reindex(data) {
  groups = data.groups;
  productById.clear();
  for (const group of groups) {
    for (const item of group.items) {
      if (!productById.has(item.id)) productById.set(item.id, { ...item, category: group.title });
    }
  }
  if (!groups.some(group => group.id === category)) category = "";
  let changed = false;
  for (const [id, item] of saved) {
    const current = productById.get(id);
    if (!current || JSON.stringify(item) === JSON.stringify(current)) continue;
    saved.set(id, current);
    changed = true;
  }
  if (changed) saveLocally();
}

window.catalogUpdate = (key, data, loading, error) => {
  const previous = state(key);
  states.set(key, { data: data || previous.data, loading, error });
  if (data && key === "catalog") reindex(data);
  if (data && key === "news" && !data.next && data.items.length>5 && data.pages>1) {
    // The previous release cached the entire news archive in one file.
    data.pages = 1;
  }
  if (data && (key === "news" || key.startsWith("news|"))) {
    for (const item of data.items) newsById.set(item.id, item);
  }
  loadRoute();
  const path = route();
  if (path.page === "products" && key === "catalog" && screen.querySelector("#search")) updateCatalog();
  else if (path.page === "saved" || stateKey(path) === key ||
      (key === "catalog" && path.page === "product") || (key === newsKey() && path.page === "news" && path.id && !state(stateKey(path)).data)) render(false);
};

function modelText(model) {
  return text(model).replace(/\//g, "/<wbr>");
}

function heading(title, caption = "") {
  return '<h1 class="page-title">' + text(title) + "</h1>" +
    (caption ? '<p class="intro">' + text(caption) + "</p>" : "");
}

function requestStatus(key) {
  const { data, loading, error } = state(key);
  if (!error) {
    return loading && !data ? '<p class="request-status" role="status">Loading from ARTRED…</p>' : "";
  }
  if (key === "catalog" && route().page === "home" && productById.size) {
    if (error.includes("verification required")) {
      return '<button class="sync-note" data-verify>Verify to update the catalog ' + icon("arrow", 15) + '</button>';
    }
    return '<a class="sync-note" href="#products" data-category="">Viewing saved catalog · Update details ' +
      icon("arrow", 15) + '</a>';
  }
  if (error.includes("verification required")) {
    return '<div class="request-status request-error"><div>ARTRED needs a website check to update.' +
      (data ? ' You can still browse saved content.' : '') + '</div><button class="button" data-verify>Verify</button></div>';
  }
  if (error.includes("Request limit reached")) {
    return '<div class="request-status request-error"><div role="status">' + text(error) +
      '</div><button type="button" class="button" data-retry="' + text(key) + '">Retry</button></div>';
  }
  const message = data ? "Refresh incomplete. Showing available cached content." : "Could not load from ARTRED.";
  return '<div class="request-status request-error"><div><span role="status">' + text(message) + '</span>' +
    '<details><summary>Connection details</summary>' + text(error) + '</details></div>' +
    '<button type="button" class="button" data-retry="' + text(key) + '">Retry</button></div>';
}

function image(url, className, alt, lazy = true) {
  if (!url) return '<span class="' + className + ' image-empty"></span>';
  return '<img class="' + className + '" src="/media?source=' + encodeURIComponent(url) + '&amp;revision=' + imageRevision +
    '" alt="' + text(alt) + '" decoding="async" draggable="false"' + (lazy ? ' loading="lazy"' : "") + '>';
}

function saveButton(product) {
  const active = saved.has(product.id);
  const label = (active ? "Remove from saved: " : "Save ") + product.model;
  return '<button type="button" class="save" data-save="' + text(product.id) +
    '" aria-label="' + text(label) + '" aria-pressed="' + active + '">' + icon("saved", 18) + "</button>";
}

function productLink(product) {
  return '#product/' + encodeURIComponent(product.id);
}

function productCard(product) {
  return '<article class="product-card"><a class="product-link" data-product href="' + productLink(product) + '">' +
    '<div class="product-thumb">' + image(product.image, "product-photo", "") + '</div>' +
    '<div class="card-copy"><h3>' + modelText(product.model) + "</h3>" +
    (product.subtitle ? '<span class="subtitle">' + text(product.subtitle) + '</span>' : "") + '</div></a>' +
    saveButton(product) + "</article>";
}

function productGrid(products) {
  return '<div class="grid">' + products.map(productCard).join("") + "</div>";
}

function filters() {
  const choices = [{ id: "", title: "All" }, ...groups];
  return groups.length ? choices.map(group => '<button class="chip" type="button" data-category="' + text(group.id) +
    '" aria-pressed="' + (group.id === category) + '">' + text(group.title) + "</button>").join("") : "";
}

function selectedGroups() {
  return category ? groups.filter(group => group.id === category) : groups;
}

function filteredList() {
  const catalog = state("catalog");
  if (!catalog.data) return "";
  const term = query.trim().toLowerCase();
  const ids = new Set();
  const urls = new Set();
  const sections = selectedGroups().map(group => {
    const products = group.items.filter(item => {
      if (!item.model.toLowerCase().includes(term) || ids.has(item.id) || urls.has(item.url)) return false;
      ids.add(item.id);
      urls.add(item.url);
      return true;
    });
    if (group.unavailable) return '<section class="product-group"><div class="section-header"><h2>' + text(group.title) +
      '</h2></div><div class="empty">This category is unavailable. Use Retry to load it.</div></section>';
    if (!products.length) return category && !group.items.length ? '<div class="empty">No models are currently listed in this category.</div>' : "";
    return '<section class="product-group"><div class="section-header"><h2>' + text(group.title) +
      '</h2><span class="count">' + products.length + (products.length === 1 ? " product" : " products") +
      "</span></div>" + productGrid(products) + "</section>";
  }).join("");
  return sections || '<div class="empty">No models match your search in this catalog view.</div>';
}

function homePage() {
  const featured = groups.find(g => /scrubber/i.test(g.title) && g.items.length)?.items[0] || productById.values().next().value;
  const hero = featured ? `<a data-product class="hero" href="${productLink(featured)}">
    <div><p class="eyebrow">Model spotlight</p><h1>${text(featured.model)}</h1>
    <p>${text(featured.subtitle)}</p><strong>Explore ${icon("arrow",16)}</strong></div>
    ${image(featured.image,"hero-photo","",false)}</a>` : "";
  return requestStatus("catalog") + hero + `<div class="section-header"><h2>Equipment</h2>
    <a href="#products" data-category="">View all ${icon("arrow",15)}</a></div>` +
    groups.map(group => `<a class="range" href="#products" data-category="${text(group.id)}">
      ${group.items.length ? image(group.items[0].image,"range-photo","") : icon("products",28)}
      <div><h3>${text(group.title)}</h3><span>${group.unavailable ? "Unavailable" : group.items.length+" models"}</span></div>
      ${icon("arrow",19)}</a>`).join("");
}

function catalogPage() {
  return heading("Catalog") + '<div id="catalog-status">' + requestStatus("catalog") + '</div><label class="search">' + icon("search", 19) +
    '<input id="search" type="search" aria-label="Search models" aria-describedby="search-scope" placeholder="Search models" value="' +
    text(query) + '" autocomplete="off" spellcheck="false"></label>' +
    '<p id="search-scope" class="search-scope">Search covers loaded models in the selected category.</p>' +
    '<div id="filters" class="filters" aria-label="Product categories">' + filters() +
    '</div><section id="product-list">' + filteredList() + "</section>";
}

function updateCatalog() {
  screen.querySelector("#catalog-status").innerHTML = requestStatus("catalog");

  screen.querySelector("#filters").innerHTML = filters();
  screen.querySelector("#product-list").innerHTML = filteredList();
}

function productGallery(product, photos) {
  if (photos.length <= 1) {
    return photos.length ? '<div class="detail-media">' + image(photos[0], "detail-photo", product.model, false) + '</div>' : "";
  }
  const slides = photos.map((url, i) =>
    image(url, "gallery-slide", product.model + " photo " + (i + 1) + " of " + photos.length, i > 0)).join("");
  const thumbnails = photos.map((url, i) =>
    '<button class="gallery-thumb" type="button" data-photo-index="' + i + '" aria-label="View photo ' +
    (i + 1) + '" aria-pressed="false">' + image(url, "thumb-photo", "") + '</button>').join("");
  return '<section class="detail-media" data-gallery="' + text(product.id) + '" aria-label="' +
    text(product.model) + ' photos"><div class="gallery-stage">' +
    '<div class="gallery-track" data-gallery-track>' + slides + '</div>' +
    '<span class="gallery-count" data-gallery-count role="status">1 / ' + photos.length + '</span>' +
    '<button class="gallery-arrow previous" type="button" data-photo-step="-1" aria-label="Previous photo" disabled>' +
    icon("back", 16) + '</button><button class="gallery-arrow next" type="button" data-photo-step="1" aria-label="Next photo">' +
    icon("arrow", 16) + '</button></div><div class="gallery-thumbnails" aria-label="Choose a photo">' +
    thumbnails + '</div></section>';
}

function blocks(content, showImages = true) {
  return content.map(([kind, value, alt]) => kind === "text" ?
    '<p class="body-text">' + text(value) + '</p>' :
    (showImages ? image(value, "article-photo", alt || "") : "")).join("");
}

function productPage(id) {
  const product = getProduct(id);
  const back = '<div class="detail-top"><a class="back" href="#' + productOrigin + '">' + icon("back", 17) +
    ' Back</a>' + (product ? saveButton(product) : "") + '</div>';
  if (!product) return back + requestStatus("catalog") +
    (state("catalog").loading ? "" : '<div class="empty">This model is unavailable in the loaded catalog.</div>');
  const key = "product|" + product.url;
  const details = state(key).data;
  const photos = details?.photos.length ? details.photos : [product.image].filter(Boolean);
  const pdfs = (details?.pdfs || []).map((url, i, list) =>
    '<button type="button" class="button primary" data-pdf="' + text(url) + '">' + icon("pdf", 17) +
    ' Brochure PDF' + (list.length > 1 ? " " + (i + 1) : "") + '</button>').join("");
  const sections = details ?
    (details.specs.length ? '<div class="section-header"><h2>Specifications</h2></div><dl class="specs">' +
      details.specs.map(([name, value]) => '<div>' + (name ? '<dt>' + text(name) + '</dt>' : "") +
        '<dd>' + text(value) + '</dd></div>').join("") + '</dl>' : "") +
    (details.details.length ? '<h2>Details</h2><p class="intro">Tap to zoom, then drag to read.</p>' +
      details.details.map(src => image(src,"sheet","Product details")).join("") : "") : "";
  const colors = details?.colors.length ? '<div class="colors">' + details.colors.map(([name,src]) =>
    `<button data-color="${photos.indexOf(src)}">${text(name)}</button>`).join("") + '</div>' : "";
  return back + productGallery(product, photos) + colors + '<p class="eyebrow">' + text(product.category || "") + "</p>" +
    heading(details?.model || product.model, details?.title || product.subtitle || "") + requestStatus(key) +
    '<div class="actions">' + pdfs + '<a class="button" href="mailto:' + email + '">' +
    icon("mail", 17) + ' Email ARTRED</a></div>' + sections +
    '<a class="text-link" href="' + text(product.url) + '">View on ARTRED website ' + icon("arrow", 16) + "</a>";
}

function savedPage() {
  const products = [...saved.values()];
  const body = products.length ? productGrid(products) :
    '<div class="empty">Tap the bookmark on a model to save it here.<br>' +
    '<a class="button" href="#products">Browse equipment ' + icon("arrow", 15) + "</a></div>";
  return heading("Saved models", products.length ? products.length + (products.length === 1 ? " saved model" : " saved models") : "") + body;
}

function newsPager(list) {
  const total = Math.max(list?.pages || 1,state("news").data?.pages || 1);
  return total>1 ?
    `<div class="pager"><button data-step="-1" ${!newsPageIndex?"disabled":""}>Previous</button>
    ${newsPageIndex+1} / ${total}<button data-step="1" ${!list?.next?"disabled":""}>Next</button></div>` : "";
}

function newsPage(id) {
  if (id) {
    const back = '<div class="detail-top"><a class="back" href="#' + newsOrigin + '">' + icon("back", 17) + " Back</a></div>";
    const item = getArticle(id);
    if (!item) return back + requestStatus("news") +
      (state("news").loading ? "" : '<div class="empty">This article is unavailable in the loaded news list.</div>');
    const key = "article|" + item.url;
    const article = state(key).data;
    const cover = article?.cover || article?.body.find(([kind]) => kind === "image");
    return back + heading(article?.title || item.title) + '<p class="date">' + text(article?.date || item.date || "") + '</p>' +
      requestStatus(key) + (cover ? image(cover[1], "article-photo article-cover", cover[2] || item.title, false) : "") +
      (article ? blocks(article.body) : "") + '<a class="text-link" href="' +
      text(item.url) + '">Read on ARTRED website ' + icon("arrow", 15) + "</a>";
  }
  const list = state(newsKey()).data;
  const earlier = new Set();
  for (const key of newsKeys.slice(0,newsPageIndex)) {
    for (const item of state(key).data?.items || []) earlier.add(item.id);
  }
  const articles = (list?.items || []).filter(item => !earlier.has(item.id)).map(item =>
    `<a class="news-entry" data-news href="#news/${encodeURIComponent(item.id)}">
      <div class="cover">${icon("news",25)}${item.image ? image(item.image,"news-photo","") : ""}</div>
      <h2>${text(item.title)}</h2>${icon("arrow",17)}</a>`).join("");
  return heading("News") + requestStatus(newsKey()) + articles + newsPager(list);
}

function companyPage() {
  return heading("Company") + `
    <section class="company-card">
      <h2>ARTRED Smart Tech</h2>
      <p>ARTRED supplies manual and electric sweepers, ride-on sweepers and floor scrubbers to customers around the world.</p>
    </section>
    <a class="video-card" href="https://www.youtube.com/channel/UCAkkXiDOJC9l-wuuz0QaPbA">
      <span class="video-cover" aria-hidden="true">${icon("video",52)}</span>
      <span class="video-caption">Watch ARTRED on YouTube ${icon("arrow",18)}</span>
    </a>
    <section class="company-body">
      <h2>Company profile</h2>
      <p>Based in China, ARTRED makes cleaning equipment for spaces ranging from narrow aisles to large industrial floors.</p>
      <img src="media/artred-factory.jpg" alt="The ARTRED factory" width="1000" height="695">
      <p>We work with Zhoushan Linkcare Co., Ltd. on exports and overseas logistics through the Zhoushan Port Comprehensive Bonded Zone.</p>
    </section>`;
}

function updatesPage() {
  const items = [...notificationItems.values()].map(item => {
    const product = item.page === "product";
    const title = product ? item.model : item.title;
    return '<a class="news-entry" ' + (product ? "data-product" : "data-news") +
      ' href="#' + item.page + '/' + encodeURIComponent(item.id) + '"><div><p class="eyebrow">' +
      (product ? "Product" : "News") + '</p><h2>' + text(title) + '</h2></div>' + icon("arrow", 18) + '</a>';
  }).join("");
  const back = '<div class="detail-top"><a class="back" href="#products">' + icon("back", 17) + " Back</a></div>";
  return back + heading("Website updates") +
    (items ? '<div class="news-list">' + items + '</div>' : '<div class="empty">No updates to show.</div>');
}

function currentPhoto(track) {
  if (!track.clientWidth) return 0;
  return Math.min(track.children.length - 1, Math.max(0, Math.round(track.scrollLeft / track.clientWidth)));
}

function bindGallery() {
  const gallery = screen.querySelector("[data-gallery]");
  if (!gallery) return;
  const track = gallery.querySelector("[data-gallery-track]");
  const thumbs = gallery.querySelectorAll("[data-photo-index]");
  const counter = gallery.querySelector("[data-gallery-count]");
  const previous = gallery.querySelector(".previous");
  const next = gallery.querySelector(".next");
  const updateSelection = () => {
    const active = currentPhoto(track);
    photoPositions.set(gallery.dataset.gallery, active);
    counter.textContent = (active + 1) + " / " + track.children.length;
    previous.disabled = active === 0;
    next.disabled = active === track.children.length - 1;
    screen.querySelectorAll("[data-color]").forEach(b => b.setAttribute("aria-pressed", Number(b.dataset.color) === active));
    thumbs.forEach((thumb, i) => thumb.setAttribute("aria-pressed", String(i === active)));
  };
  track.scrollLeft = (photoPositions.get(gallery.dataset.gallery) || 0) * track.clientWidth;
  updateSelection();
  track.addEventListener("scroll", updateSelection, { passive: true });
}


function render(resetScroll = true) {
  const { page, id } = route();
  const top = screen.scrollTop;
  let section;
  switch (page) {
    case "product": section = productPage(id); break;
    case "saved": section = savedPage(); break;
    case "news": section = newsPage(id); break;
    case "company": section = companyPage(); break;
    case "home": section = homePage(); break;
    case "updates": section = updatesPage(); break;
    default: section = catalogPage();
  }
  screen.innerHTML = '<div class="content">' + section + "</div>";
  if (page === "product") bindGallery();
  if (page === "products" && category) screen.querySelector('.chip[aria-pressed=true]')?.scrollIntoView({block:"nearest",inline:"center"});
  const tab = page === "product" ? productOrigin : page;
  nav.innerHTML = Object.entries(tabs).map(([key, title]) =>
    '<a class="tab" href="#' + key + '"' + (key === tab ? ' aria-current="page"' : "") +
    '><span class="nav-icon">' + icon(key, 20) + "</span>" + title + "</a>").join("");
  screen.scrollTop = resetScroll ? 0 : top;
}

function cycleSaved(id) {
  const product = getProduct(id);
  if (!product) return;
  if (saved.has(id)) saved.delete(id);
  else saved.set(id, product);
  announcement.textContent = product.model + (saved.has(id) ? " saved." : " removed from saved models.");
  saveLocally();
  if (route().page === "products") screen.querySelector("#product-list").innerHTML = filteredList();
  else render(false);
}

document.querySelector("#contact-button").addEventListener("click", () => contactDialog.showModal());
document.querySelector("#contact-close").addEventListener("click", () => contactDialog.close());
contactDialog.addEventListener("click", event => {
  if (event.target === contactDialog || event.target.closest("a[href]")) contactDialog.close();
});

document.addEventListener("click", event => {
  const zoom = event.target.closest(".gallery-slide,.detail-photo,.sheet,.article-photo");
  if (zoom && zoom.src) {
    window.ArtredAndroid.zoom(new URL(zoom.src).searchParams.get("source"));
    return;
  }
  const step = event.target.closest("[data-step]");
  if (step) {
    if (Number(step.dataset.step)>0) {
      const url = state(newsKey()).data?.next;
      if (!url || newsKeys.slice(0,newsPageIndex+1).includes("news|"+url)) return;
      newsKeys[++newsPageIndex] = "news|"+url;
    } else newsPageIndex = Math.max(0,newsPageIndex-1);
    loadRoute();
    render();
    return;
  }
  const color = event.target.closest("[data-color]");
  if (color) {
    const track = screen.querySelector("[data-gallery-track]");
    if (track) track.scrollLeft = Number(color.dataset.color)*track.clientWidth;
    return;
  }
  if (event.target.closest("[data-verify]")) {
    window.ArtredAndroid.verifyWebsite();
    return;
  }
  const retry = event.target.closest("[data-retry]");
  if (retry) {
    imageRevision++;
    request(retry.dataset.retry);
    if (route().page === "products") updateCatalog();
    else render(false);
    return;
  }
  const pdf = event.target.closest("[data-pdf]");
  if (pdf) {
    window.ArtredAndroid.brochure(pdf.dataset.pdf);
    return;
  }
  const photo = event.target.closest("[data-photo-index], [data-photo-step]");
  if (photo) {
    const track = photo.closest("[data-gallery]").querySelector("[data-gallery-track]");
    const selected = photo.hasAttribute("data-photo-index") ? Number(photo.dataset.photoIndex) :
      currentPhoto(track) + Number(photo.dataset.photoStep);
    track.scrollLeft = selected * track.clientWidth;
    return;
  }
  const origin = route().page;
  if (event.target.closest("[data-product]")) {
    productOrigin = origin === "home" || origin === "saved" || origin === "updates" ? origin : "products";
  }
  if (event.target.closest("[data-news]")) newsOrigin = origin === "updates" ? "updates" : "news";
  const bookmark = event.target.closest("[data-save]");
  if (bookmark) cycleSaved(bookmark.dataset.save);
  const chip = event.target.closest("[data-category]");
  if (chip) {
    category = chip.dataset.category;
    if (origin === "home") query = "";
    else updateCatalog();
  }
});

document.addEventListener("input", event => {
  if (event.target.id !== "search") return;
  query = event.target.value;
  screen.querySelector("#product-list").innerHTML = filteredList();
});

document.addEventListener("error", event => {
  if (event.target instanceof HTMLImageElement && event.target.getAttribute("src")?.startsWith("/media?")) {
    const img = event.target;
    if (img.parentElement?.classList.contains("cover")) { img.remove(); return; }
    const fallback = document.createElement("button");
    fallback.className = img.className+" image-failed";
    fallback.textContent = window.ArtredAndroid.canVerify() ? "Verify" : "Retry image";
    fallback.onclick = e => {
      e.preventDefault();
      e.stopPropagation();
      if (window.ArtredAndroid.canVerify()) {
        window.ArtredAndroid.verifyWebsite();
        return;
      }
      img.src += "&retry="+Date.now();
      fallback.replaceWith(img);
    };
    img.replaceWith(fallback);
  }
}, true);

window.catalogBack = () => {
  if (contactDialog.open) {
    contactDialog.close();
    return true;
  }
  const { page, id } = route();
  if (page === "product") location.hash = productOrigin;
  else if (page === "news" && id) location.hash = newsOrigin;
  else if (page !== "home") location.hash = "home";
  else return false;
  return true;
};
function checkForUpdates() {
  const products = !state("catalog").loading;
  const articles = !state("news").loading;
  if (products) states.set("catalog", { ...state("catalog"), loading: true, error: "" });
  if (articles) states.set("news", { ...state("news"), loading: true, error: "" });
  if (products || articles) window.ArtredAndroid.checkUpdates(products, articles);
}

window.websiteVerified = () => {
  for (const [key, value] of states) {
    if (value.error?.includes("verification required")) states.delete(key);
  }
  window.catalogReopen();
};
window.catalogReopen = () => {
  imageRevision++;
  checkForUpdates();
  request(stateKey(route()));
  if (route().page === "products") updateCatalog();
  else render(false);
};
window.openCatalogNotification = () => {
  if (!takeNotification()) return;
  loadRoute(true);
  render();
};
window.addEventListener("hashchange", () => { loadRoute(true); render(); });
takeNotification();
checkForUpdates();
loadRoute();
render();
