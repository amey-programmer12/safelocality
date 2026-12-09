# SafeLocality — Boundary-Accurate Locality Crime Intelligence

SafeLocality is a Java 17+ / Spring Boot full-stack web application for **pre-move & pre-visit locality safety intelligence** across Indian cities. It combines exact OpenStreetMap GeoJSON colony boundaries, two-tier spatial context (Exact Area vs. ~1.5 km Surrounding), multi-source English/Hindi news archiving, optional free-tier AI JSON verification (Groq/Gemini with deterministic Java fallback), and a strictly separate resident review track.

---

## Quick Start (One-Click on Windows)

1. Unzip/open this folder.
2. **(Optional)** Open `.env` (auto-created from `.env.example` on first run) and paste any free API keys you want to use:
   - `GEOAPIFY_API_KEY=` (Geoapify OSM Bright `@2x` retina tiles, autocomplete & safe-havens fallback)
   - `GNEWS_API_KEY=` (GNews API)
   - `NEWSDATA_API_KEY=` (NewsData.io)
   - `GROQ_API_KEY=` / `GEMINI_API_KEY=` (Backend LLM JSON structuring; falls back cleanly to deterministic Java rules if blank or rate-limited)
   - *Leave keys blank to run 100% free with OpenStreetMap Photon/Nominatim, Overpass, Google News EN/HI RSS, and deterministic verification.*
3. Double-click **`start-standalone.bat`** (or run it in terminal).
   - Checks for `java`, `mvn`, and `git` (installs missing tools via `winget` where available).
   - Loads `.env` safely (handling spaces, quotes, and comments).
   - Builds `target\safelocality-1.0.0.jar` automatically if missing or if `src/` or `pom.xml` was edited.
   - Starts the server in **Standalone H2 mode** (zero MySQL installation required, persists data in `./local-data/`) and opens **`http://localhost:8080`** once ready.

---

## Project Structure (For Editing & Adding Features)

```text
safelocality/
├── start-standalone.bat            # 1-click installer, builder & standalone launcher (zero MySQL needed)
├── start-local.bat                 # 1-click launcher for local MySQL 8 mode
├── run-launcher.ps1                # Clean .env parser, winget prerequisite check, auto-build & server wait
├── pom.xml                         # Maven dependencies (Spring Web, JPA, MySQL Driver, H2)
├── .env.example                    # Blank API key template (copy to .env; .env is gitignored)
├── database/schema.sql             # MySQL 8+ Workbench schema (5 normalized tables)
└── src/
    ├── main/
    │   ├── java/com/safelocality/
    │   │   ├── SafeLocalityApplication.java       # Entry point (@EnableScheduling)
    │   │   ├── controller/AreaController.java     # REST endpoints (/api/areas/*, /api/reviews/*, /api/incidents/*)
    │   │   ├── dto/                               # Typed request/response records
    │   │   ├── entity/                            # JPA entities (Locality, Incident, IncidentSource, NewsDispute, PublicReview)
    │   │   ├── repository/                        # Spring Data JPA repositories
    │   │   └── service/
    │   │       ├── GeospatialService.java         # Geoapify/Photon autocomplete, Nominatim polygons, Overpass safe havens
    │   │       ├── MultiSourceNewsService.java    # Google News EN/HI RSS, GNews, NewsData.io, regional RSS + dedup
    │   │       ├── AiVerificationService.java     # Groq/Gemini JSON extractor + deterministic fallback
    │   │       ├── NewsVerificationService.java   # 3-layer filter, corroboration & Reliability Score (0-100)
    │   │       ├── LocalityDictionary.java        # English <-> Hindi aliases & crime keyword taxonomy
    │   │       └── AreaIntelligenceService.java   # Two-tier Haversine separation, caching & daily scheduler
    │   └── resources/
    │       ├── application.properties             # Default MySQL + env var bindings
    │       ├── application-standalone.properties  # Embedded H2 file-DB profile (zero SQL setup)
    │       └── static/index.html                  # Leaflet + Tailwind responsive UI (4 tabs)
    └── test/                                      # Unit & Spring Boot integration tests
```

---

## Developing & Rebuilding After Edits

After modifying Java classes or `src/main/resources/static/index.html`:
```powershell
mvn package
```
Or simply re-run **`start-standalone.bat`** — it detects newer files under `src/` or `pom.xml`, runs `mvn package`, and launches the updated app.

To switch from standalone H2 mode to **MySQL 8** later:
1. Run `database/schema.sql` in MySQL Workbench.
2. Fill in `DB_URL`, `DB_USERNAME`, and `DB_PASSWORD` in `.env`.
3. Double-click **`start-local.bat`**.
