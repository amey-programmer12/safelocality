package com.safelocality.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.safelocality.entity.Incident;
import com.safelocality.entity.IncidentSource;
import com.safelocality.entity.Locality;
import com.safelocality.repository.IncidentRepository;
import com.safelocality.repository.IncidentSourceRepository;
import com.safelocality.repository.NewsDisputeRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Multi-Source "All-News" Archiver:
 * 1. Google News RSS (English hl=en-IN + Hindi hl=hi)
 * 2. Serper.dev Google Web Search (2014-2026 web archives + local portals when SERPER_API_KEY is set)
 * 3. Free News APIs (GNews + NewsData.io when API keys are configured)
 * 4. Direct Local Newspaper RSS Feeds (TOI Bhopal/Indore, Free Press Journal, Patrika, Nai Dunia)
 */
@Service
public class MultiSourceNewsService {

    private static final Logger log = LoggerFactory.getLogger(MultiSourceNewsService.class);
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(8);
    private static final Duration LIVE_NEWS_CACHE_TTL = Duration.ofMinutes(30);

    private static final List<LocalFeed> LOCAL_NEWSPAPER_FEEDS = List.of(
            new LocalFeed("Times of India Bhopal", "https://timesofindia.indiatimes.com/rssfeeds/3947060.cms"),
            new LocalFeed("Times of India Indore", "https://timesofindia.indiatimes.com/rssfeeds/3947071.cms"),
            new LocalFeed("Free Press Journal MP", "https://www.freepressjournal.in/stories.rss"),
            new LocalFeed("Patrika Madhya Pradesh", "https://www.patrika.com/rss/madhya-pradesh-news/"),
            new LocalFeed("Nai Dunia", "https://www.naidunia.com/rss/madhya-pradesh-news.xml")
    );

    private final HttpClient httpClient;
    private final ObjectMapper objectMapper;
    private final LocalityDictionary dictionary;
    private final NewsVerificationService verificationService;
    private final AiVerificationService aiVerificationService;
    private final IncidentRepository incidentRepository;
    private final IncidentSourceRepository incidentSourceRepository;
    private final NewsDisputeRepository newsDisputeRepository;
    private final ExecutorService fetchExecutor = Executors.newFixedThreadPool(6);
    private final Map<String, CachedLiveNews> liveNewsCache = new ConcurrentHashMap<>();

    @Value("${safelocality.gnews.api-key:}")
    private String gnewsApiKey;

    @Value("${safelocality.newsdata.api-key:}")
    private String newsdataApiKey;

    @Value("${SERPER_API_KEY:}")
    private String serperApiKey;

    @Value("${safelocality.ai.max-calls-per-batch:15}")
    private int maxAiCallsPerBatch;

    public MultiSourceNewsService(
            ObjectMapper objectMapper,
            LocalityDictionary dictionary,
            NewsVerificationService verificationService,
            AiVerificationService aiVerificationService,
            IncidentRepository incidentRepository,
            IncidentSourceRepository incidentSourceRepository,
            NewsDisputeRepository newsDisputeRepository
    ) {
        this.objectMapper = objectMapper;
        this.dictionary = dictionary;
        this.verificationService = verificationService;
        this.aiVerificationService = aiVerificationService;
        this.incidentRepository = incidentRepository;
        this.incidentSourceRepository = incidentSourceRepository;
        this.newsDisputeRepository = newsDisputeRepository;
        this.httpClient = HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NORMAL)
                .connectTimeout(REQUEST_TIMEOUT)
                .build();
    }

    private record LocalFeed(String publisher, String url) {
    }

    public record LiveNewsItem(
            String id,
            String region,
            String areaLabel,
            String crimeType,
            String headline,
            String description,
            String source,
            String publishedAt,
            String url,
            String imageUrl
    ) {
    }

    private record CachedLiveNews(Instant expiresAt, List<LiveNewsItem> articles) {
    }

    public record RawArticle(
            String publisher,
            String headline,
            String description,
            String url,
            LocalDate publishedDate,
            String channelName
    ) {
    }

    public record ArchiveStats(
            int articlesFetched,
            int articlesPassedVerification,
            int incidentsCreatedOrUpdated,
            int sourcesArchived,
            String healthNote
    ) {
    }

    public List<LiveNewsItem> fetchLiveLocalNews(String area, String city, int limit) {
        String safeArea = area == null ? "" : area.trim();
        String safeCity = (city == null || city.isBlank()) ? "Bhopal" : city.trim();
        String cacheKey = (safeArea + "|" + safeCity).toLowerCase(Locale.ROOT);

        CachedLiveNews cached = liveNewsCache.get(cacheKey);
        if (cached != null && Instant.now().isBefore(cached.expiresAt())) {
            return cached.articles().size() > limit
                    ? cached.articles().subList(0, limit)
                    : cached.articles();
        }

        String twoYearsAgo = LocalDate.now().minusYears(2).toString();
        String hindiArea = dictionary.getPrimaryHindiTerm(safeArea);
        String hindiCity = dictionary.getPrimaryHindiTerm(safeCity);

        String enQuery = safeArea.isBlank()
                ? "\"" + safeCity + "\" after:" + twoYearsAgo
                : "\"" + safeArea + "\" \"" + safeCity + "\" after:" + twoYearsAgo;

        String hiAreaTerm = hindiArea.isBlank() ? safeArea : hindiArea;
        String hiCityTerm = hindiCity.isBlank() ? safeCity : hindiCity;
        String hiQuery = safeArea.isBlank()
                ? "\"" + hiCityTerm + "\" after:" + twoYearsAgo
                : "\"" + hiAreaTerm + "\" \"" + hiCityTerm + "\" after:" + twoYearsAgo;

        List<CompletableFuture<List<RawArticle>>> futures = new ArrayList<>();
        futures.add(CompletableFuture.supplyAsync(() -> fetchGoogleNewsRss(enQuery, "en-IN", "IN:en"), fetchExecutor));
        futures.add(CompletableFuture.supplyAsync(() -> fetchGoogleNewsRss(hiQuery, "hi", "IN:hi"), fetchExecutor));

        String resolvedSerperKey = resolveKey(serperApiKey, "SERPER_API_KEY");
        if (!resolvedSerperKey.isBlank()) {
            futures.add(CompletableFuture.supplyAsync(
                    () -> fetchSerperSearch(resolvedSerperKey, enQuery, "Serper-EN"), fetchExecutor));
            futures.add(CompletableFuture.supplyAsync(
                    () -> fetchSerperSearch(resolvedSerperKey, hiQuery, "Serper-HI"), fetchExecutor));
        }

        List<RawArticle> fetched = new ArrayList<>();
        for (CompletableFuture<List<RawArticle>> f : futures) {
            try {
                fetched.addAll(f.join());
            } catch (Exception e) {
                log.debug("Live local news batch failed: {}", e.getMessage());
            }
        }

        List<String> cityTerms = dictionary.getCityTerms(safeCity);
        List<String> competingCities = dictionary.getCompetingCities(safeCity);
        List<String> localityTerms = safeArea.isBlank() ? List.of() : dictionary.getLocalityTerms(safeArea, null);

        List<LiveNewsItem> results = new ArrayList<>();
        Set<String> seenUrls = new HashSet<>();
        Set<String> seenHeadlines = new HashSet<>();

        for (RawArticle a : fetched) {
            if (a.url() == null || a.url().isBlank() || a.headline() == null || a.headline().isBlank()) {
                continue;
            }
            String url = a.url().trim();
            String title = a.headline().trim();
            String desc = a.description() == null ? "" : a.description().trim();
            String fullText = title + " " + desc;

            boolean hasTargetCity = dictionary.containsAnyTerm(fullText, cityTerms);
            boolean headlineHasCompetingCity = dictionary.containsAnyTerm(title, competingCities);
            if (headlineHasCompetingCity && !hasTargetCity) {
                continue;
            }

            if (!safeArea.isBlank()) {
                boolean matchesArea = fullText.toLowerCase(Locale.ROOT).contains(safeArea.toLowerCase(Locale.ROOT))
                        || dictionary.containsAnyTerm(fullText, localityTerms);
                if (!matchesArea) {
                    continue;
                }
            }

            String normHeadline = dictionary.normalize(title);
            if (!seenUrls.add(url) || !seenHeadlines.add(normHeadline)) {
                continue;
            }

            LocalDate pubDate = a.publishedDate() != null ? a.publishedDate() : LocalDate.now();
            String crimeType = dictionary.classifyCrimeType(fullText).orElse("LOCAL_NEWS");

            results.add(new LiveNewsItem(
                    Integer.toHexString(url.hashCode()),
                    "india",
                    safeArea.isBlank() ? safeCity : safeArea + ", " + safeCity,
                    crimeType,
                    title,
                    desc.isBlank() ? title : desc,
                    a.publisher() == null || a.publisher().isBlank() ? "Google News" : a.publisher(),
                    pubDate + "T05:30:00+05:30",
                    url,
                    ""
            ));
        }

        results.sort(Comparator.comparing(LiveNewsItem::publishedAt).reversed());
        List<LiveNewsItem> immutable = List.copyOf(results);
        liveNewsCache.put(cacheKey, new CachedLiveNews(Instant.now().plus(LIVE_NEWS_CACHE_TTL), immutable));

        return immutable.size() > limit ? immutable.subList(0, limit) : immutable;
    }

    @Transactional
    public ArchiveStats collectAndArchiveForLocality(Locality locality) {
        return collectWindow(locality, null, null, true);
    }

    @Transactional
    public ArchiveStats collectAndArchiveWindow(Locality locality, LocalDate afterDate, LocalDate beforeDate) {
        return collectWindow(locality, afterDate, beforeDate, false);
    }

    private ArchiveStats collectWindow(
            Locality locality,
            LocalDate afterDate,
            LocalDate beforeDate,
            boolean includeLocalDirectFeeds
    ) {
        String areaName = locality.getName();
        String city = locality.getCity();
        String hindiArea = dictionary.getPrimaryHindiTerm(areaName);
        String hindiCity = dictionary.getPrimaryHindiTerm(city);

        String dateSuffix = (afterDate != null && beforeDate != null)
                ? " after:" + afterDate + " before:" + beforeDate
                : "";

        String enQuery = areaName + " \"" + city + "\" (crime OR theft OR robbery OR snatching OR murder OR assault OR police)" + dateSuffix;
        String hiQueryArea = hindiArea.isBlank() ? areaName : hindiArea;
        String hiQueryCity = hindiCity.isBlank() ? city : hindiCity;
        String hiQuery = hiQueryArea + " " + hiQueryCity + " (चोरी OR लूट OR हत्या OR मारपीट OR झपटमारी OR पुलिस)" + dateSuffix;

        List<CompletableFuture<List<RawArticle>>> futures = new ArrayList<>();
        futures.add(CompletableFuture.supplyAsync(() -> fetchGoogleNewsRss(enQuery, "en-IN", "IN:en"), fetchExecutor));
        futures.add(CompletableFuture.supplyAsync(() -> fetchGoogleNewsRss(hiQuery, "hi", "IN:hi"), fetchExecutor));

        String resolvedSerperKey = resolveKey(serperApiKey, "SERPER_API_KEY");
        if (!resolvedSerperKey.isBlank()) {
            futures.add(CompletableFuture.supplyAsync(
                    () -> fetchSerperSearch(resolvedSerperKey, enQuery, "Serper-EN"), fetchExecutor));
            futures.add(CompletableFuture.supplyAsync(
                    () -> fetchSerperSearch(resolvedSerperKey, hiQuery, "Serper-HI"), fetchExecutor));
        }

        if (gnewsApiKey != null && !gnewsApiKey.isBlank()) {
            futures.add(CompletableFuture.supplyAsync(
                    () -> fetchGNewsApi(areaName + " " + city + " crime", afterDate, beforeDate), fetchExecutor));
        }
        if (newsdataApiKey != null && !newsdataApiKey.isBlank() && afterDate == null) {
            futures.add(CompletableFuture.supplyAsync(
                    () -> fetchNewsDataApi(areaName + " " + city), fetchExecutor));
        }
        if (includeLocalDirectFeeds) {
            for (LocalFeed feed : LOCAL_NEWSPAPER_FEEDS) {
                futures.add(CompletableFuture.supplyAsync(() -> fetchRssFeed(feed.url(), feed.publisher(), "LocalRSS"), fetchExecutor));
            }
        }

        List<RawArticle> allFetched = new ArrayList<>();
        Set<String> activeChannels = new LinkedHashSet<>();
        for (CompletableFuture<List<RawArticle>> f : futures) {
            try {
                List<RawArticle> batch = f.join();
                allFetched.addAll(batch);
                for (RawArticle a : batch) {
                    activeChannels.add(a.channelName());
                }
            } catch (Exception e) {
                log.debug("Source batch failed: {}", e.getMessage());
            }
        }

        int passed = 0;
        int incidentsTouched = 0;
        int sourcesSaved = 0;
        int aiCallsUsed = 0;
        Set<Long> touchedIds = new HashSet<>();
        boolean allowAiInThisBatch = (afterDate == null);

        for (RawArticle article : allFetched) {
            if (article.url() == null || article.url().isBlank() || article.headline() == null || article.headline().isBlank()) {
                continue;
            }
            boolean canCallAi = allowAiInThisBatch && aiCallsUsed < maxAiCallsPerBatch;
            AiVerificationService.StructuredIncidentExtraction extracted = aiVerificationService.verifyAndExtract(
                    article.headline(),
                    article.description(),
                    article.publishedDate(),
                    locality.getName(),
                    locality.getParentArea(),
                    locality.getCity(),
                    locality.getPoliceStation(),
                    canCallAi
            );
            if ("GROQ_AI".equals(extracted.verificationEngine()) || "GEMINI_AI".equals(extracted.verificationEngine())) {
                aiCallsUsed++;
            }
            if (!extracted.accepted()) {
                continue;
            }
            passed++;

            LocalDate incidentDate = extracted.date() != null ? extracted.date() : LocalDate.now();
            String dedupKey = buildDedupKey(incidentDate, locality.getId(), extracted.crimeType());

            Incident incident = incidentRepository.findByDedupKey(dedupKey).orElse(null);
            if (incident == null) {
                incident = new Incident();
                incident.setLocality(locality);
                incident.setCrimeType(extracted.crimeType());
                incident.setIncidentDate(incidentDate);
                incident.setExactLocation(extracted.exactLocation());
                incident.setSummary(extracted.shortSummary());
                incident.setSourceType("NEWS");
                incident.setPrimaryHeadline(truncate(article.headline(), 500));
                incident.setDedupKey(dedupKey);
                incident.setCorroborationCount(0);
                incident.setVerificationStatus("SINGLE_SOURCE");
                try {
                    incident = incidentRepository.saveAndFlush(incident);
                } catch (DataIntegrityViolationException ex) {
                    incident = incidentRepository.findByDedupKey(dedupKey).orElse(null);
                    if (incident == null) {
                        continue;
                    }
                }
            } else {
                boolean updatedMeta = false;
                if ((incident.getExactLocation() == null || incident.getExactLocation().isBlank())
                        && extracted.exactLocation() != null && !extracted.exactLocation().isBlank()) {
                    incident.setExactLocation(extracted.exactLocation());
                    updatedMeta = true;
                }
                if ((incident.getSummary() == null || incident.getSummary().isBlank())
                        && extracted.shortSummary() != null && !extracted.shortSummary().isBlank()) {
                    incident.setSummary(extracted.shortSummary());
                    updatedMeta = true;
                }
                if (updatedMeta) {
                    incidentRepository.save(incident);
                }
            }

            String safeUrl = truncate(article.url().trim(), 1000);
            if (!incidentSourceRepository.existsByIncidentIdAndSourceUrl(incident.getId(), safeUrl)) {
                IncidentSource src = new IncidentSource();
                src.setIncident(incident);
                src.setPublisher(truncate(article.publisher(), 150));
                src.setHeadline(truncate(article.headline(), 500));
                src.setSourceUrl(safeUrl);
                src.setPublishedDate(incidentDate);
                try {
                    incidentSourceRepository.saveAndFlush(src);
                    sourcesSaved++;

                    int newCount = Math.max(1, incident.getCorroborationCount() + 1);
                    incident.setCorroborationCount(newCount);
                    long disputes = newsDisputeRepository.countByIncidentId(incident.getId());
                    incident.setVerificationStatus(verificationService.resolveVerificationStatus(newCount, disputes));
                    incidentRepository.save(incident);
                    if (touchedIds.add(incident.getId())) {
                        incidentsTouched++;
                    }
                } catch (DataIntegrityViolationException dupEx) {
                    log.debug("Duplicate source URL skipped for incident {}: {}", incident.getId(), safeUrl);
                }
            }
        }

        String health = activeChannels.isEmpty()
                ? "Google News EN/HI + Local RSS queried (0 items matched HTTP/feed)"
                : "Active feeds: " + String.join(", ", activeChannels);

        return new ArchiveStats(allFetched.size(), passed, incidentsTouched, sourcesSaved, health);
    }

    public static String buildDedupKey(LocalDate incidentDate, Long localityId, String crimeType) {
        return incidentDate + "_" + localityId + "_" + crimeType.toUpperCase(Locale.ROOT);
    }

    private String resolveKey(String prop, String envName) {
        if (prop != null && !prop.isBlank()) return prop.trim();
        String env = System.getenv(envName);
        return env != null ? env.trim() : "";
    }

    private List<RawArticle> fetchSerperSearch(String apiKey, String query, String channelName) {
        try {
            String body = objectMapper.writeValueAsString(Map.of(
                    "q", query,
                    "gl", "in",
                    "num", 10
            ));
            HttpRequest req = HttpRequest.newBuilder(URI.create("https://google.serper.dev/search"))
                    .timeout(REQUEST_TIMEOUT)
                    .header("X-API-KEY", apiKey)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body))
                    .build();

            HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() != 200) {
                return List.of();
            }
            JsonNode organic = objectMapper.readTree(resp.body()).path("organic");
            List<RawArticle> list = new ArrayList<>();
            for (JsonNode item : organic) {
                String title = item.path("title").asText("");
                String link = item.path("link").asText("");
                String snippet = item.path("snippet").asText("");
                String dateStr = item.path("date").asText("");
                String publisher = extractDomainPublisher(link);
                LocalDate date = parseSerperDate(dateStr);
                list.add(new RawArticle(publisher, title, snippet, link, date, channelName));
            }
            return list;
        } catch (Exception e) {
            log.debug("Serper search failed: {}", e.getMessage());
            return List.of();
        }
    }

    private String extractDomainPublisher(String link) {
        try {
            String host = URI.create(link).getHost();
            if (host != null) {
                return host.replaceFirst("^www\\.", "");
            }
        } catch (Exception ignored) {}
        return "Web News";
    }

    private LocalDate parseSerperDate(String raw) {
        if (raw == null || raw.isBlank()) {
            return LocalDate.now();
        }
        String s = raw.trim();
        List<DateTimeFormatter> fmts = List.of(
                DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.ENGLISH),
                DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH),
                DateTimeFormatter.ofPattern("MMM dd, yyyy", Locale.ENGLISH)
        );
        for (DateTimeFormatter fmt : fmts) {
            try {
                return LocalDate.parse(s, fmt);
            } catch (Exception ignored) {}
        }
        return parseIsoDate(s);
    }

    private List<RawArticle> fetchGoogleNewsRss(String query, String hl, String ceid) {
        String url = "https://news.google.com/rss/search?q=" + encode(query)
                + "&hl=" + encode(hl) + "&gl=IN&ceid=" + encode(ceid);
        return fetchRssFeed(url, "Google News (" + hl + ")", "GoogleNews-" + hl);
    }

    private List<RawArticle> fetchRssFeed(String feedUrl, String defaultPublisher, String channelName) {
        try {
            HttpRequest req = HttpRequest.newBuilder(URI.create(feedUrl))
                    .timeout(REQUEST_TIMEOUT)
                    .header("User-Agent", "Mozilla/5.0 (compatible; SafeLocalityBot/1.0)")
                    .header("Accept", "application/rss+xml, application/xml, text/xml")
                    .GET()
                    .build();

            HttpResponse<byte[]> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofByteArray());
            if (resp.statusCode() != 200 || resp.body() == null || resp.body().length == 0) {
                return List.of();
            }

            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            DocumentBuilder builder = factory.newDocumentBuilder();
            Document doc = builder.parse(new ByteArrayInputStream(resp.body()));

            NodeList items = doc.getElementsByTagName("item");
            List<RawArticle> articles = new ArrayList<>();
            for (int i = 0; i < items.getLength(); i++) {
                Element item = (Element) items.item(i);
                String rawTitle = getTagText(item, "title");
                String link = getTagText(item, "link");
                String desc = stripHtml(getTagText(item, "description"));
                String pubDateStr = getTagText(item, "pubDate");
                String sourceTag = getTagText(item, "source");

                String publisher = !sourceTag.isBlank() ? sourceTag : defaultPublisher;
                String headline = rawTitle;

                int dashIdx = rawTitle.lastIndexOf(" - ");
                if (dashIdx > 10 && dashIdx < rawTitle.length() - 3) {
                    if (sourceTag.isBlank()) {
                        publisher = rawTitle.substring(dashIdx + 3).trim();
                    }
                    headline = rawTitle.substring(0, dashIdx).trim();
                }

                LocalDate pubDate = parseRssDate(pubDateStr);
                articles.add(new RawArticle(publisher, headline, desc, link, pubDate, channelName));
            }
            return articles;
        } catch (Exception e) {
            log.debug("RSS fetch failed for {}: {}", feedUrl, e.getMessage());
            return List.of();
        }
    }

    private List<RawArticle> fetchGNewsApi(String query, LocalDate afterDate, LocalDate beforeDate) {
        try {
            StringBuilder url = new StringBuilder("https://gnews.io/api/v4/search?q=")
                    .append(encode(query))
                    .append("&country=in&max=10&apikey=")
                    .append(encode(gnewsApiKey));
            if (afterDate != null) {
                url.append("&from=").append(afterDate).append("T00:00:00Z");
            }
            if (beforeDate != null) {
                url.append("&to=").append(beforeDate).append("T23:59:59Z");
            }

            HttpRequest req = HttpRequest.newBuilder(URI.create(url.toString()))
                    .timeout(REQUEST_TIMEOUT)
                    .GET()
                    .build();
            HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() != 200) {
                return List.of();
            }
            JsonNode articlesNode = objectMapper.readTree(resp.body()).path("articles");
            List<RawArticle> list = new ArrayList<>();
            for (JsonNode node : articlesNode) {
                String title = node.path("title").asText("");
                String desc = node.path("description").asText("");
                String link = node.path("url").asText("");
                String publisher = node.path("source").path("name").asText("GNews");
                LocalDate date = parseIsoDate(node.path("publishedAt").asText(""));
                list.add(new RawArticle(publisher, title, desc, link, date, "GNews"));
            }
            return list;
        } catch (Exception e) {
            log.debug("GNews API call failed: {}", e.getMessage());
            return List.of();
        }
    }

    private List<RawArticle> fetchNewsDataApi(String query) {
        try {
            String url = "https://newsdata.io/api/1/news?apikey=" + encode(newsdataApiKey)
                    + "&q=" + encode(query) + "&country=in";
            HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                    .timeout(REQUEST_TIMEOUT)
                    .GET()
                    .build();
            HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() != 200) {
                return List.of();
            }
            JsonNode results = objectMapper.readTree(resp.body()).path("results");
            List<RawArticle> list = new ArrayList<>();
            for (JsonNode node : results) {
                String title = node.path("title").asText("");
                String desc = node.path("description").asText("");
                String link = node.path("link").asText("");
                String publisher = node.path("source_id").asText("NewsData.io");
                LocalDate date = parseIsoDate(node.path("pubDate").asText(""));
                list.add(new RawArticle(publisher, title, desc, link, date, "NewsData.io"));
            }
            return list;
        } catch (Exception e) {
            log.debug("NewsData.io API call failed: {}", e.getMessage());
            return List.of();
        }
    }

    private String getTagText(Element parent, String tag) {
        NodeList nl = parent.getElementsByTagName(tag);
        if (nl.getLength() == 0 || nl.item(0) == null) {
            return "";
        }
        return nl.item(0).getTextContent() == null ? "" : nl.item(0).getTextContent().trim();
    }

    private LocalDate parseRssDate(String raw) {
        if (raw == null || raw.isBlank()) {
            return LocalDate.now();
        }
        try {
            return ZonedDateTime.parse(raw.trim(), DateTimeFormatter.RFC_1123_DATE_TIME).toLocalDate();
        } catch (Exception ignored) {
        }
        return parseIsoDate(raw);
    }

    private LocalDate parseIsoDate(String raw) {
        if (raw == null || raw.isBlank()) {
            return LocalDate.now();
        }
        try {
            return OffsetDateTime.parse(raw.trim()).toLocalDate();
        } catch (Exception ignored) {
        }
        try {
            if (raw.length() >= 10) {
                return LocalDate.parse(raw.substring(0, 10));
            }
        } catch (Exception ignored) {
        }
        return LocalDate.now();
    }

    private String stripHtml(String input) {
        return input == null ? "" : input.replaceAll("<[^>]+>", " ").replaceAll("\\s+", " ").trim();
    }

    private String truncate(String val, int maxLen) {
        if (val == null) {
            return "";
        }
        return val.length() <= maxLen ? val : val.substring(0, maxLen);
    }

    private String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}