# SafeLocality — Deployment & Setup Checklist

## 1. Local MySQL Workbench Setup
1. Open **MySQL Workbench** and connect to your local MySQL 8+ server (`localhost:3306`).
2. Run [`database/schema.sql`](database/schema.sql) to create `safelocality_db` and all 5 normalized tables (`localities`, `incidents`, `incident_sources`, `news_disputes`, `public_reviews`).
3. Verify tables:
   ```sql
   USE safelocality_db;
   SHOW TABLES;
   ```

## 2. Environment Variables (Zero Hardcoded Secrets)
Set these environment variables locally or in your cloud provider dashboard:

| Variable | Required? | Default / Example | Purpose |
|---|---|---|---|
| `DB_URL` | Optional locally | `jdbc:mysql://localhost:3306/safelocality_db?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC&characterEncoding=UTF-8` | MySQL JDBC URL |
| `DB_USERNAME` | Yes | `root` | MySQL username |
| `DB_PASSWORD` | Yes | *(your MySQL password)* | MySQL password |
| `GEOAPIFY_API_KEY` | Optional | *(empty)* | Enables Geoapify OSM Bright `@2x` retina tiles, dynamic Indian autocomplete & Geoapify Places fallback |
| `GNEWS_API_KEY` | Optional | *(empty)* | Enables GNews API alongside Google News EN/HI RSS + local RSS |
| `NEWSDATA_API_KEY` | Optional | *(empty)* | Enables NewsData.io alongside Google News EN/HI RSS + local RSS |
| `GROQ_API_KEY` | Optional | *(empty)* | Backend-only free-tier AI JSON structuring (`llama-3.1-8b-instant`) with automatic deterministic fallback |
| `GEMINI_API_KEY` | Optional | *(empty)* | Backend-only free-tier Google AI Studio JSON structuring (`gemini-2.0-flash`) with automatic deterministic fallback |
| `CACHE_TTL_HOURS` | Optional | `6` | MySQL-first cache duration before re-querying external news/AI APIs |
| `PORT` | Optional | `8080` | HTTP server port |

## 3. Build & Run Locally
```bash
cd safelocality
mvn clean package
java -jar target/safelocality-1.0.0.jar
```
Open `http://localhost:8080` in your browser.

## 4. Historical Backfill Command
Trigger a 24-month chunked historical backfill for any Indian locality:
```bash
curl -X POST "http://localhost:8080/api/admin/backfill?area=Kolar+Road,+Bhopal&months=24"
```

## 5. Free Cloud Deployment (Render / Railway + Managed MySQL)
1. Provision a free/managed **MySQL 8** instance (Railway MySQL, Aiven, or TiDB/RDS) and execute `database/schema.sql`.
2. Deploy the Spring Boot service using Java 17+:
   - **Build command:** `mvn clean package -DskipTests`
   - **Start command:** `java -Dserver.port=$PORT -jar target/safelocality-1.0.0.jar`
3. Set `DB_URL`, `DB_USERNAME`, `DB_PASSWORD`, and optional `GEOAPIFY_API_KEY`, `GNEWS_API_KEY`, `NEWSDATA_API_KEY`, `GROQ_API_KEY`, `GEMINI_API_KEY` in the cloud dashboard environment variables (never commit keys to Git or expose AI keys in `index.html`).
4. Keep `@Scheduled` daily archiver active (`safelocality.scheduler.daily-cron=0 30 2 * * *`) so tracked localities accumulate permanent news history daily.
