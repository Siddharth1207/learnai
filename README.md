# learnai

Spring Boot service that reads a document (PDF, DOCX, TXT, ... via Apache Tika), extracts structured fields
(with an LLM when configured, regex fallback otherwise) and returns a **PASS / FAIL** verdict based on a set of rules.

## Rules

| # | Id | Description |
|---|----|-------------|
| 1 | `NAME_WITHOUT_SPECIAL_CHARACTERS` | Document must include a name made of letters separated by single spaces (no digits, symbols or punctuation). Pattern configurable via `learnai.rules.name.pattern`. |

### Adding a rule

1. Add any new field the rule needs to `DocumentFields` (and the AI prompt in `AiFieldExtractor` if it needs extraction).
2. Create a `@Component` implementing `ValidationRule` in `com.learnai.rules.impl` (use `@Order` to control order).

All `ValidationRule` beans are picked up automatically; a document passes only if every rule passes.

## Running

Requires Java 17+.

```bash
./mvnw spring-boot:run
```

Enable AI (Google Gemini, free tier). Get an API key at https://aistudio.google.com/apikey:

```bash
export LEARNAI_CHAT_MODEL=google-genai
export GEMINI_API_KEY=...
# optional: export GEMINI_MODEL=gemini-2.5-flash
./mvnw spring-boot:run
```

Without these variables the app uses `RegexFieldExtractor`, which reads a line like `Name: John Doe`.

## Audio transcription

`POST /api/audio/transcribe` sends the audio to Gemini, which transcribes it. Requires
`LEARNAI_CHAT_MODEL=google-genai` and `GEMINI_API_KEY`; otherwise it returns 503.

| Param | Description |
|-------|-------------|
| `file` | Audio file (wav, mp3, aiff, aac, ogg, flac; max 14MB). Non-audio files get 415 |
| `inputLanguage` | Spoken language as an ISO-639-1 code (`hi`) or English name (`Hindi`) |

If `inputLanguage` is not English, the transcript is translated to English with a second Gemini call. The English text is
saved to a new file in `learnai.audio.output-dir` (default `./transcripts`, env `LEARNAI_AUDIO_OUTPUT_DIR`).

```bash
curl -F file=@clip.mp3 -F inputLanguage=Hindi http://localhost:8080/api/audio/transcribe
```

```json
{
  "inputLanguage": "hi",
  "transcript": "नमस्ते दुनिया",
  "translated": true,
  "englishText": "Hello world",
  "savedFile": "transcripts/transcript-20261116-210501-1a2b3c4d-en.txt"
}
```

## Vector search (MongoDB Atlas Vector Search)

Text is embedded with Gemini (`gemini-embedding-001`) and stored in MongoDB; searches use `$vectorSearch`.
Locally, MongoDB runs in Docker using the `mongodb/mongodb-atlas-local` image (supports Atlas Vector Search).

1. Start MongoDB (Docker Desktop on Windows, PowerShell or cmd, from the project folder):

   ```powershell
   docker compose up -d
   docker compose ps   # wait until learnai-mongodb is "healthy"
   ```

   It listens on `localhost:27017` with user/password `learnai`/`learnai`. Data is kept in Docker volumes;
   `docker compose down -v` deletes it.

2. Run the app with AI and vector search enabled (PowerShell):

   ```powershell
   $env:LEARNAI_CHAT_MODEL="google-genai"
   $env:GEMINI_API_KEY="..."
   $env:LEARNAI_VECTOR_STORE="mongodb-atlas"
   .\mvnw.cmd spring-boot:run
   ```

   On startup the app creates the `vector_store` collection and the `vector_index` search index.

| Env var | Default | Description |
|---------|---------|-------------|
| `LEARNAI_VECTOR_STORE` | `none` | `mongodb-atlas` enables vector search; otherwise `/api/vectors/**` returns 503 |
| `MONGODB_URI` | built from the vars below | Full connection string (overrides the vars below) |
| `MONGODB_HOST` / `MONGODB_PORT` | `localhost` / `27017` | MongoDB address |
| `MONGODB_USERNAME` / `MONGODB_PASSWORD` | `learnai` / `learnai` | Also used by `docker-compose.yml` to create the user |
| `MONGODB_DATABASE` | `learnai` | Database name |
| `LEARNAI_EMBEDDING_MODEL` | value of `LEARNAI_CHAT_MODEL` | `google-genai` enables Gemini embeddings |
| `GEMINI_EMBEDDING_MODEL` | `gemini-embedding-001` | Embedding model (index dimensions are set from it) |
| `LEARNAI_VECTOR_COLLECTION` / `LEARNAI_VECTOR_INDEX` | `vector_store` / `vector_index` | Collection and search index names |
| `LEARNAI_VECTOR_FILTER_FIELDS` | `source,category` | Metadata fields usable in `filter` |

Changing the embedding model or filter fields requires dropping the existing search index (or using a new index name).

```bash
# Store text with metadata (max 100 documents per request)
curl -H 'Content-Type: application/json' \
  -d '{"documents":[{"text":"Invoice 42 for John Doe, total 100 EUR","metadata":{"category":"invoice"}}]}' \
  http://localhost:8080/api/vectors/documents
# -> {"ids":["4c1f..."]}

# Upload a file (PDF, DOCX, TXT, ...); it is split into chunks with metadata source=<file name>
curl -F file=@form.pdf -F category=form http://localhost:8080/api/vectors/documents/upload

# Semantic search (topK default 4, similarityThreshold 0..1 default 0, filter optional)
curl -H 'Content-Type: application/json' \
  -d '{"query":"how much does John owe?","topK":3,"filter":"category == '\''invoice'\''"}' \
  http://localhost:8080/api/vectors/search
# -> [{"id":"4c1f...","text":"Invoice 42 ...","score":0.83,"metadata":{"category":"invoice"}}]

# Delete by id
curl -X DELETE 'http://localhost:8080/api/vectors/documents?ids=4c1f...'
```

The integration test `MongoVectorSearchIT` runs against the Docker MongoDB with a local fake embedding model (no API key):
`LEARNAI_MONGODB_IT=true ./mvnw test -Dtest=MongoVectorSearchIT`.

## Property listings (sellers) and purchases (buyers)

Sellers list **URBAN** or **RURAL** properties with coordinates, either by filling a form or by speaking. Listings are
stored in MongoDB (`properties` collection) first and are searchable from there with no LLM involved. When the vector
store is enabled their text is also embedded (`category` metadata `property-urban` / `property-rural`), so buyers can
search in natural language (typed or spoken) with additional semantic matches. The search is RAG: hard filters and
keyword matches come from MongoDB, optional vector matches are added (similarity ≥ 0.9), market statistics are
aggregated from MongoDB, and Gemini writes the buyer answer and market summary. Repeated or similar searches are
served from a semantic cache (MongoDB, cosine similarity ≥ 0.9) and never reach the vector store or Gemini.

| Endpoint | Description |
|----------|-------------|
| `POST /api/properties` | Create a listing from the form (JSON below) |
| `POST /api/properties/voice` | Create a listing from the seller's voice description (multipart) |
| `GET /api/properties?propertyType=&status=&listingType=` | List listings (`URBAN`/`RURAL`, `AVAILABLE`/`SOLD`, `SALE`/`RENT`) |
| `GET /api/properties/{id}` | Get a listing (masked public view) |
| `POST /api/properties/search` | Buyer search (RAG) with optional filters |
| `POST /api/properties/search/voice` | Buyer search from a spoken request (multipart) |
| `POST /api/properties/{id}/purchase` | Buy or rent a listing at its listed price (409 if already taken) |
| `GET /api/properties/{id}/purchase` | Get the purchase of a sold/rented listing |
| `POST /api/properties/{id}/videos` | Upload an optional walkthrough video (multipart `file`) |
| `POST /api/properties/{id}/services/CONTACT_UNLOCK` | Paid unlock of the full address and seller contact (₹199) |
| `POST /api/properties/{id}/services/DOCUMENT_VERIFICATION` | Paid document verification report (₹499) |
| `POST /api/properties/{id}/services/SITE_VISIT` | Paid site-visit booking (₹199) |
| `POST /api/properties/{id}/services/LOCATION_INSIGHTS` | Paid real-time internet research with a buy/rent/hold recommendation (₹799, needs `TAVILY_API_KEY`) |
| `POST /api/payments/razorpay/verify` | Confirms the ids Razorpay Checkout returned after payment |
| `POST /api/payments/razorpay/webhook` | Signed Razorpay webhook (`payment.captured`, `order.paid`, `payment.failed`, `refund.*`) |
| `GET /api/payments/orders/{id}` | Order state; polls Razorpay and fulfils deferred work while pending |
| `POST /api/payments/orders/{id}/cancel` | Abandons an unpaid checkout and records the reason |
| `POST /api/payments/orders/{id}/refund` | Admin refund (`X-Admin-Key` = `LEARNAI_ADMIN_KEY`) |
| `GET /api/payments/orders/{id}/events` | Payment audit trail for the order |

The rent, video, privacy and paid-service contract is specified in
[docs/property-services-api.md](docs/property-services-api.md). The same endpoints are stubbed in
`learningaiui/wiremock/` so the Angular app can run without this service.

Public listing responses mask the seller contact, street/postal address and rural survey number. Full values are only
returned by a purchase or a paid `CONTACT_UNLOCK` order.


Requirements: MongoDB (`docker compose up -d`) for all endpoints. Voice endpoints need `LEARNAI_CHAT_MODEL=google-genai`
and `GEMINI_API_KEY` (503 otherwise). Search works with MongoDB alone; `LEARNAI_VECTOR_STORE=mongodb-atlas` adds
semantic matches and `GEMINI_API_KEY` adds the answer, market summary and embedding-based cache reuse. Listings
created while the vector store is disabled are saved and searchable from MongoDB (`vectorDocumentId: null`). The
default `LEARNAI_VECTOR_FILTER_FIELDS` (`source,category`) is enough; no index change is needed. The paid
`LOCATION_INSIGHTS` report needs `TAVILY_API_KEY` (free tier at [tavily.com](https://tavily.com)) and answers `503`
without it; Gemini only rewrites the summaries, the verdict also works without it.

### Form

```bash
curl -H 'Content-Type: application/json' http://localhost:8080/api/properties -d '{
  "sellerName": "Asha Verma", "sellerContact": "+91 98100 00001", "propertyType": "URBAN",
  "title": "2BHK near Koregaon Park metro", "description": "Sunny flat with a balcony",
  "address": {"street": "12 MG Road", "locality": "Koregaon Park", "city": "Pune", "state": "Maharashtra", "postalCode": "411001", "country": "India"},
  "coordinates": {"latitude": 18.5362, "longitude": 73.8940},
  "area": 1200, "areaUnit": "SQ_FT", "price": 9500000, "currency": "INR",
  "listingType": "SALE",
  "urban": {"buildingType": "apartment", "apartmentName": "Lotus Residency", "tower": "Tower B · Flat 504", "bedrooms": 2, "bathrooms": 2, "floor": 5, "totalFloors": 12, "furnishing": "semi-furnished", "parking": true, "amenities": "Lift, gym, covered parking"}
}'
```

Required: `sellerName`, `sellerContact`, `propertyType`, `address.city`, `coordinates` (latitude -90..90, longitude
-180..180), `area` + `areaUnit` (`SQ_FT`, `SQ_M`, `SQ_YD`, `ACRE`, `HECTARE`) and `price`. `currency` defaults to `INR`
and `title` to e.g. "Urban property in Pune". Use `urban` only for URBAN listings and `rural` only for RURAL ones:

```json
"rural": {"landUse": "orchard", "surveyNumber": "Khasra 145/2", "ownershipType": "Freehold", "crop": "Grapes", "soilType": "black", "waterSource": "borewell", "irrigated": true, "roadAccess": true, "electricity": true}
```

For rent, set `"listingType": "RENT"` and add `"deposit": 300000`; `price` is then the monthly rent.
`listingType` defaults to `SALE`. The seller can pick coordinates on a map in the app, or send device GPS values.

### Voice

The audio goes through the same speech-to-text and translation as `/api/audio/transcribe`, then Gemini extracts the
property fields from the English text. Optional form fields override what was spoken; send the device's GPS location
as `latitude`/`longitude`, since sellers rarely speak coordinates.

```bash
curl -F file=@listing.mp3 -F inputLanguage=Hindi -F sellerContact="+91 98100 00002" -F listingType=RENT \
  -F latitude=18.8268 -F longitude=74.3741 http://localhost:8080/api/properties/voice
# 201 -> {"transcription": {...}, "property": {...}}
```

If required details are missing, the response is **422** with the transcript, the extracted `draft` and the missing
fields. Complete the draft and submit it to `POST /api/properties`:

```json
{"message": "The voice description is missing required property details",
 "transcription": {"inputLanguage": "hi", "englishText": "I want to sell 5 acres of mango orchard ...", ...},
 "draft": {"propertyType": "RURAL", "area": 5, "areaUnit": "ACRE", "price": null, ...},
 "errors": [{"field": "price", "message": "must not be null"}]}
```

### Buyer search (RAG)

```bash
curl -H 'Content-Type: application/json' http://localhost:8080/api/properties/search -d '{
  "query": "farm land with water near Pune under 50 lakh",
  "propertyType": "RURAL", "listingType": "SALE", "maxPrice": 5000000,
  "near": {"latitude": 18.52, "longitude": 73.86}, "radiusKm": 100, "topK": 5
}'
# -> {"query": "...", "answer": "Listing 9f2c... fits best: 5-acre irrigated orchard ...",
#     "results": [{"property": {...}, "score": 0.81, "distanceKm": 58.3}],
#     "marketResearch": {"listingCount": 4, "averagePrice": 5200000, "medianPrice": 4800000,
#       "minPrice": 3500000, "maxPrice": 7500000, "averagePricePerSqFt": 42.5,
#       "listingsByCity": {"Pune": 3, "Nashik": 1}, "aiSummary": "..."}}
```

Only `query` is required. Sold listings are never returned. `answer` is null when no chat model is configured;
`marketResearch.aiSummary` is null in the same case. `score` is the higher of the vector similarity and the share of
query keywords found in the listing (0..1). Spoken search takes the same filters as form fields:

```bash
curl -F file=@request.mp3 -F inputLanguage=hi -F maxPrice=5000000 -F latitude=18.52 -F longitude=73.86 -F radiusKm=100 \
  http://localhost:8080/api/properties/search/voice
```

#### Search pipeline (MongoDB first, LLM only for new requests)

1. **Semantic cache** (`property_search_cache` collection). A request reuses a cached response when the hard filters
   match, the entry is younger than `learnai.search-cache.ttl` (1 hour) and the query embeddings are at least
   `learnai.search-cache.similarity-threshold` (0.9) similar. A hit skips every step below. Without an embedding model
   (no `GEMINI_API_KEY`), only an exact case-insensitive query match is served from the cache. Creating or selling a
   listing bumps a corpus version stored in `property_search_state`, so stale results are never returned.
2. **MongoDB matches.** `PropertyCatalog` applies the hard filters (`status=AVAILABLE`, type, listing type, price range,
   radius) in the query and ranks the listings by how many of the buyer's words appear in the stored text (title,
   description, city, urban/rural details). If no listing shares a keyword, the newest filtered listings are returned.
3. **Optional vector matches.** When the vector store is enabled, listings whose embedding is at least
   `learnai.vector.search-threshold` (0.9) similar are merged in; a failure here only logs and the MongoDB matches are
   returned, so search keeps working without Mongo Atlas or Gemini.
4. **Answer and market research.** Gemini writes the buyer answer from the matched listings (masked text) and a market
   summary from MongoDB aggregates: count, average/median/min/max price, price per square foot, average rent deposit
   for `RENT` searches and listings per city. Both are generated only on a cache miss and then cached.

Listings are saved in MongoDB before indexing. Set `LEARNAI_VECTOR_INDEX_ON_CREATE=false` to skip vector indexing
entirely (listings are still created and found by steps 2-4).

| Env var | Default | Description |
|---------|---------|-------------|
| `LEARNAI_VECTOR_SEARCH_THRESHOLD` | `0.9` | minimum vector similarity for a search match |
| `LEARNAI_VECTOR_INDEX_ON_CREATE` | `true` | embed new listings after they are saved |
| `LEARNAI_SEARCH_CACHE_ENABLED` | `true` | enable the MongoDB semantic search cache |
| `LEARNAI_SEARCH_CACHE_THRESHOLD` | `0.9` | cosine similarity needed to reuse a cached search |
| `LEARNAI_SEARCH_CACHE_TTL` | `PT1H` | how long a cached search stays valid |

### Purchase

```bash
curl -H 'Content-Type: application/json' -d '{"buyerName": "Neha Singh", "buyerContact": "neha@example.com"}' \
  http://localhost:8080/api/properties/{id}/purchase
# 201 -> {"id": "...", "propertyId": "...", "price": 9500000, "currency": "INR", "coordinates": {...},
#         "sellerName": "Asha Verma", "buyerName": "Neha Singh", "purchasedAt": "..."}
```

The listing is marked `SOLD` atomically, so only one buyer can succeed; others get 409. The purchase is stored in the
`purchases` collection and the listing is removed from the vector store.

`PropertyMongoIT` covers listing, search and purchase against the Docker MongoDB without an API key:
`LEARNAI_MONGODB_IT=true ./mvnw test -Dtest=PropertyMongoIT`.

### Walkthrough videos

```bash
curl -F file=@walkthrough.mp4 http://localhost:8080/api/properties/{id}/videos
# 201 -> {"id": "...", "url": "/api/properties/{id}/videos/...", "contentType": "video/mp4", ...}
# Stream it (HTTP Range works, so <video> can seek):
curl -o clip.mp4 http://localhost:8080/api/properties/{id}/videos/{videoId}
```

MP4, MOV and WebM up to 50 MB are accepted (`415`/`413` otherwise). Files are stored under
`learnai.videos.dir` (default `videos`, env `LEARNAI_VIDEOS_DIR`) and the metadata on the listing.

### Paid services and Razorpay

Payments run through the **official Razorpay MCP server** in the local Docker Desktop MCP Toolkit. The backend starts
`docker mcp gateway run --profile profile --transport stdio` on the first payment request, creates the Razorpay order
over MCP, and verifies Checkout signatures locally (the Key Secret never reaches the browser). A paid service requires
the listing to be `AVAILABLE` (409 otherwise); without Razorpay configuration the endpoint answers `503` with a
message that says what is missing.

Setup:

1. Docker Desktop → **MCP Toolkit** → **Razorpay** → configure **Key ID** and **Key Secret** (test keys are fine).
2. Start the backend with the same values plus the webhook secret:
   `RAZORPAY_KEY_ID=rzp_test_... RAZORPAY_KEY_SECRET=... RAZORPAY_WEBHOOK_SECRET=... ./mvnw spring-boot:run`.
3. Optional: in the Razorpay dashboard add the webhook `https://<your-host>/api/payments/razorpay/webhook` with the
   events `payment.captured`, `payment.failed` and `refund.processed` and the secret from step 2 (needed when the buyer
   pays but the browser never calls verify, e.g. a closed tab).
4. Set `LEARNAI_ADMIN_KEY` to enable the refund endpoint. For demos without keys use
   `LEARNAI_PAYMENTS_MODE=simulated`, which marks orders `PAID` directly (the WireMock UI uses this behaviour).

Flow:

1. `POST /api/properties/{id}/services/{code}` stores the order as `PAYMENT_PENDING` and returns its `payment`
   (`orderId`, `keyId`, `amountPaise`, `currency`, `checkoutName`, `expiresAt`).
2. The Angular page loads Razorpay Checkout (`checkout.js`) with those ids and opens the payment window.
3. On success the browser posts the three checkout ids to `/api/payments/razorpay/verify`; the backend checks
   `HMAC-SHA256(orderId|paymentId, keySecret)`, captures an authorized payment if needed, and only then releases
   `sellerContact`/`fullAddress`, the verification report, the meeting or the location report. Signed webhooks do the
   same when the browser goes away, and `GET /api/payments/orders/{id}` polls Razorpay as a third path. All three are
   idempotent.
4. Closing the window without paying leaves the order pending; the page can reopen Checkout or cancel it
   (`POST /api/payments/orders/{id}/cancel`). Razorpay orders expire on their own; pending orders are marked
   `CANCELLED`/`EXPIRED` after `learnai.payments.pending-ttl` (30 minutes).
5. `POST /api/payments/orders/{id}/refund` with the `X-Admin-Key` header refunds a captured payment through
   Razorpay and marks the order `REFUNDED`; the unlocked details are hidden again.

`LOCATION_INSIGHTS` research is deferred until the payment is confirmed, so abandoned checkouts spend no Tavily
credits. Order states: `PAYMENT_PENDING`, `PAID`, `CANCELLED`, `REFUNDED`, `FAILED` (`REQUESTED` is reserved for an
asynchronous provider). Every step is appended to the `payment_events` collection and the application log.

```bash
# 1) Create the order; response carries payment.orderId and payment.keyId
curl -H 'Content-Type: application/json' -d '{"buyerName": "Neha Singh", "buyerContact": "neha@example.com"}' \
  http://localhost:8080/api/properties/{id}/services/CONTACT_UNLOCK

# 2) After Checkout succeeds
curl -H 'Content-Type: application/json' -d '{"razorpayOrderId": "order_...", "razorpayPaymentId": "pay_...",
  "razorpaySignature": "..."}' http://localhost:8080/api/payments/razorpay/verify

# 3) Poll (also fulfils deferred work), cancel or refund
curl http://localhost:8080/api/payments/orders/{orderId}
curl -H 'Content-Type: application/json' -d '{"reason": "Buyer changed their mind"}' \
  http://localhost:8080/api/payments/orders/{orderId}/cancel
curl -X POST -H 'X-Admin-Key: ...' http://localhost:8080/api/payments/orders/{orderId}/refund
curl http://localhost:8080/api/payments/orders/{orderId}/events
```

With `LEARNAI_PAYMENTS_MODE=simulated` the same order requests return `PAID` immediately (no checkout) and refunds are
recorded locally; this is what the tests and the WireMock demo use.

Orders are stored in `property_service_orders`. `CONTACT_UNLOCK` returns `sellerContact` and `fullAddress`,
`DOCUMENT_VERIFICATION` returns a `verification` report and `SITE_VISIT` returns a `meeting` with `scheduledAt` in IST.

`LOCATION_INSIGHTS` searches the live web (Tavily, including `gov.in`/`nic.in` for transport, roads, water and
planning) for eight KPIs around the locality — upcoming metro/railway/bus-stand projects, road widening, water and
sanitation, power upgrades, schools, hospitals, new construction and price trends, RERA/permissions — and returns
`locationInsights`:

```json
"locationInsights": {
  "location": "Koregaon Park, Pune, Maharashtra, India",
  "generatedAt": "2026-11-21T16:20:00Z",
  "recommendation": "BUY",
  "suitabilityScore": 86,
  "summary": "Suitability score 86/100, verdict BUY ...",
  "kpis": [
    {"key": "transport", "label": "Transport and connectivity", "impact": "POSITIVE",
     "summary": "Pune Metro line 3 is approved with a station near the locality.",
     "sources": [{"title": "Metro line 3 approved", "url": "https://pune.gov.in/...", "publishedDate": "2026-11-01"}]}
  ],
  "sources": [{"title": "Metro line 3 approved", "url": "https://pune.gov.in/..."}]
}
```

Each report is generated after the payment is confirmed (live mode) or at order time (simulated mode), so an
abandoned checkout does not spend Tavily credits; the verdict is rule-based (risks such as land acquisition or
a stay order force `HOLD`, otherwise the weighted KPI score decides `BUY`/`RENT`/`HOLD` for the listing type) and
Gemini writes the KPI and overall narratives. Search snippets are a research aid: confirm approvals, distances and
project timelines with the municipal corporation or RERA before paying a token amount.

## API

```bash
# Validate an uploaded document
curl -F file=@form.pdf http://localhost:8080/api/documents/validate

# Validate raw text
curl -H 'Content-Type: application/json' -d '{"text":"Name: John Doe"}' \
  http://localhost:8080/api/documents/validate-text

# List active rules
curl http://localhost:8080/api/rules
```

Example response:

```json
{
  "verdict": "FAIL",
  "extractionStrategy": "regex",
  "extractedFields": { "name": "John@Doe" },
  "results": [
    {
      "ruleId": "NAME_WITHOUT_SPECIAL_CHARACTERS",
      "description": "Document must include a name without special characters",
      "passed": false,
      "message": "Name 'John@Doe' contains special characters"
    }
  ]
}
```
