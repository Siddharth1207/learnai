# Property services API (rent, videos, privacy, paid services)

This document is the contract for the rent, video, privacy and paid-service endpoints. They are
implemented in `PropertyController` / `PropertyService` / `PropertyServiceOrders` /
`PropertyVideoService`; the Angular app (`learningaiui`) can point either at this service or at the
WireMock stubs in `learningaiui/wiremock/`.

All paths are under `/api/properties`. JSON unless multipart is stated. Errors keep the existing
problem responses (`404` unknown listing, `409` unavailable, `422` incomplete voice draft).

## Summary of changes

| Area | Change |
|------|--------|
| Listing type | `listingType` (`SALE` or `RENT`) on every listing, default `SALE` |
| Rent | `deposit` (security deposit, INR) allowed for `RENT`; `price` is the monthly rent |
| Urban fields | `urban.apartmentName`, `urban.tower`, `urban.amenities` |
| Rural fields | `rural.surveyNumber`, `rural.ownershipType`, `rural.crop` |
| Video | Optional walkthrough video per listing, uploaded after creation |
| Privacy | Public listing responses mask contact details, full street address and survey number |
| Paid services | Contact/address unlock, document verification, site-visit booking and a live location-research report |
| Map | Coordinates already exist; the app now lets the seller pick them on a map instead of relying only on GPS |
| Search | MongoDB-first matching plus optional vector (≥ 0.9), semantic cache (≥ 0.9, 1 h TTL) and `marketResearch` in the response |

## Endpoints

| Method | Path | Purpose |
|--------|------|---------|
| `GET` | `/api/properties?propertyType=&status=&listingType=` | List listings; `listingType` is a new optional filter |
| `GET` | `/api/properties/{id}` | Public listing (masked, see below) |
| `POST` | `/api/properties` | Create a listing, with the new fields below |
| `POST` | `/api/properties/voice` | Create from voice; accept optional `listingType` override |
| `POST` | `/api/properties/{id}/videos` | Upload one walkthrough video (multipart `file`) |
| `GET` | `/api/properties/{id}/videos/{videoId}` | Stream the video (HTTP Range supported) |
| `POST` | `/api/properties/{id}/services/CONTACT_UNLOCK` | Paid unlock of full address and seller contact |
| `POST` | `/api/properties/{id}/services/DOCUMENT_VERIFICATION` | Paid title/survey/ownership verification |
| `POST` | `/api/properties/{id}/services/SITE_VISIT` | Paid site-visit booking (date + time required) |
| `POST` | `/api/properties/{id}/services/LOCATION_INSIGHTS` | Paid real-time web research with a buy/rent/hold recommendation |
| `POST` | `/api/payments/razorpay/verify` | Verify the ids Razorpay Checkout returned after payment |
| `POST` | `/api/payments/razorpay/webhook` | Signed Razorpay webhook (raw body + `X-Razorpay-Signature`) |
| `GET` | `/api/payments/orders/{id}` | Current order; polls Razorpay and fulfils deferred work while pending |
| `POST` | `/api/payments/orders/{id}/cancel` | Cancel a pending checkout (`{"reason": "..."}`) |
| `POST` | `/api/payments/orders/{id}/refund` | Admin refund; requires `X-Admin-Key` |
| `GET` | `/api/payments/orders/{id}/events` | Payment audit trail |

Purchases (`POST /{id}/purchase`) keep their current behaviour. A `RENT` listing is still
purchase/booking-like: the buyer commits at the listed monthly rent; `409` when already taken.

## Buyer search (MongoDB first, LLM only for new requests)

`POST /api/properties/search` and `/api/properties/search/voice` keep their request bodies. The response gains one
additive field, `marketResearch` (clients that ignore unknown fields need no change):

```json
{
  "query": "farm land with water near Pune under 50 lakh",
  "answer": "Listing 9f2c... fits best: ...",
  "results": [{ "property": { "id": "rural-sale-3", "...": "..." }, "score": 0.81, "distanceKm": 58.3 }],
  "marketResearch": {
    "listingCount": 4,
    "averagePrice": 5200000,
    "medianPrice": 4800000,
    "minPrice": 3500000,
    "maxPrice": 7500000,
    "averagePricePerSqFt": 42.5,
    "averageDeposit": null,
    "listingsByCity": { "Pune": 3, "Nashik": 1 },
    "aiSummary": "Farms near Pune average about 52 lakh..."
  }
}
```

- `averageDeposit` is present only for `RENT` searches; `averagePricePerSqFt` is null when no listing has an area.
- `aiSummary` is null when no chat model is configured (`answer` is null in the same case). Statistics are still
  returned because they come from MongoDB.

Pipeline for every search:

1. **Semantic cache** (`property_search_cache`): reused when the hard filters match, the entry is younger than
   `learnai.search-cache.ttl` (1 h) and the query embeddings have cosine similarity ≥
   `learnai.search-cache.similarity-threshold` (0.9). A hit returns the cached `answer`, `results` and
   `marketResearch`; the transcription is never cached. Without an embedding model only exact query text hits.
2. **MongoDB**: `status=AVAILABLE` and the filters (`propertyType`, `listingType`, `minPrice`, `maxPrice`,
   `radiusKm`/`near`) are applied in the query; listings are ranked by the share of the buyer's words found in the
   stored text (title, description, city, urban/rural details). The newest filtered listings are used when no
   keyword matches.
3. **Vector (optional)**: when the vector store is enabled, listings with similarity ≥
   `learnai.vector.search-threshold` (0.9) are merged in; vector failures are logged and ignored.
4. **LLM (optional)**: Gemini writes `answer` from the masked listing text and `aiSummary` from the aggregates.
   Both are produced only on a cache miss, then stored in the cache.

Creating a listing or marking one sold bumps the corpus version in `property_search_state`, which invalidates all
cached searches. Listings are saved in MongoDB before vector indexing; `LEARNAI_VECTOR_INDEX_ON_CREATE=false` skips
indexing without affecting search.

## Create / listing body

```json
{
  "sellerName": "Asha Verma",
  "sellerContact": "+91 98100 00001",
  "propertyType": "URBAN",
  "title": "Sunlit 2BHK near Koregaon Park metro",
  "description": "East-facing apartment five minutes from the metro.",
  "address": {
    "street": "12 MG Road, Flat 504, Lotus Residency",
    "locality": "Koregaon Park",
    "city": "Pune",
    "district": "Pune",
    "state": "Maharashtra",
    "postalCode": "411001",
    "country": "India"
  },
  "coordinates": { "latitude": 18.5362, "longitude": 73.894 },
  "area": 1180,
  "areaUnit": "SQ_FT",
  "price": 9500000,
  "currency": "INR",
  "listingType": "SALE",
  "deposit": null,
  "urban": {
    "buildingType": "apartment",
    "apartmentName": "Lotus Residency",
    "tower": "Tower B · Flat 504",
    "bedrooms": 2,
    "bathrooms": 2,
    "floor": 5,
    "totalFloors": 12,
    "furnishing": "semi-furnished",
    "parking": true,
    "amenities": "Lift, power backup, gym, clubhouse, covered parking"
  },
  "rural": null
}
```

Rural example:

```json
"rural": {
  "landUse": "Agriculture",
  "surveyNumber": "Khasra 145/2",
  "ownershipType": "Freehold",
  "crop": "Grapes (Thompson seedless)",
  "soilType": "Black cotton",
  "waterSource": "Borewell + farm pond",
  "irrigated": true,
  "roadAccess": true,
  "electricity": true
}
```

Validation additions:

- `listingType` defaults to `SALE`.
- `deposit` is non-negative and only meaningful for `RENT`; reject on `SALE` or ignore it (do not expose it).
- `urban` fields still only allowed for `URBAN`, `rural` only for `RURAL`.
- Voice: add an optional multipart `listingType` parameter, treated like the other overrides.

## Public listing masking

`GET /api/properties`, `GET /api/properties/{id}` and search results must not expose the complete
address or contact before a paid unlock.

| Field | Public value |
|-------|--------------|
| `details.sellerContact` | Masked, e.g. `+91 ••••• 00001` or `n•••@example.com` |
| `details.address.street` | `null` |
| `details.address.postalCode` | `null` |
| `details.address.locality`, `city`, `district`, `state` | Kept (approximate location) |
| `details.rural.surveyNumber` | `null`; ownership type and crop may stay |
| `details.sellerName` | Kept (owner name is not contact data) |
| `videos` | Included, with public (or short-lived signed) URLs |

Do not rely on the client to mask. The purchase receipt and the paid-service order may contain the
full values because the buyer has already paid/committed.

## Videos

`POST /api/properties/{id}/videos`, `multipart/form-data`, field `file`.

- Accepted: `video/mp4`, `video/quicktime`, `video/webm`; max 50 MB (`415`/`413` otherwise).
- Files are stored under `learnai.videos.dir` (default `videos`, env `LEARNAI_VIDEOS_DIR`) as
  `<propertyId>/<videoId>` and streamed by the API, never served from the classpath.
- Return `201`:

```json
{
  "id": "video-1",
  "url": "/api/properties/urban-sale-1/videos/video-1",
  "contentType": "video/mp4",
  "sizeBytes": 788493,
  "uploadedAt": "2026-11-19T09:10:00Z"
}
```

`Property.videos` is a list of these objects. Deleting/replacing a listing should delete its files.
Only the seller (authenticated owner) may upload; anonymous uploads must not be accepted in production.

## Paid services

`POST /api/properties/{id}/services/{code}` where `code` is `CONTACT_UNLOCK`,
`DOCUMENT_VERIFICATION`, `SITE_VISIT` or `LOCATION_INSIGHTS`.

Request:

```json
{
  "buyerName": "Neha Singh",
  "buyerContact": "neha@example.com",
  "preferredDate": "2026-11-25",
  "preferredTime": "15:30"
}
```

`buyerName` and `buyerContact` are required. `preferredDate` + `preferredTime` are required for
`SITE_VISIT` only, must be in the future, and are read as IST (`+05:30`).

### Payment lifecycle

Payments are collected through the official Razorpay MCP server in the local Docker Desktop MCP Toolkit
(`docker mcp gateway run --profile profile --transport stdio`). The backend keeps the Key Secret and verifies the
Checkout signature itself; only the public `keyId` is sent to the browser.

1. **Create** — `POST /api/properties/{id}/services/{code}` saves the order as `PAYMENT_PENDING` and creates a
   Razorpay order. The response carries `payment`:

   ```json
   {
     "id": "9a0c...",
     "propertyId": "urban-sale-1",
     "service": "CONTACT_UNLOCK",
     "amount": 199,
     "currency": "INR",
     "status": "PAYMENT_PENDING",
     "purchasedAt": "2026-11-19T09:15:00Z",
     "payment": {
       "provider": "RAZORPAY",
       "orderId": "order_R7uLw5FqXc9tYz",
       "keyId": "rzp_test_...",
       "amountPaise": 19900,
       "currency": "INR",
       "status": "CREATED",
       "checkoutName": "Dealer Free Properties",
       "createdAt": "2026-11-19T09:15:00Z",
       "expiresAt": "2026-11-19T09:45:00Z"
     }
   }
   ```

   The service result (`sellerContact`/`fullAddress`, `verification`, `meeting`, `locationInsights`) is **not**
   included while the order is pending; the response goes through `PaidServiceOrder.publicView()`. If Razorpay is not
   configured (keys missing, Docker not running, profile invalid) the endpoint answers `503` with an actionable
   message and saves nothing.

2. **Pay** — the Angular page loads `https://checkout.razorpay.com/v1/checkout.js` with `key`, `order_id`, `amount`
   (= `amountPaise`), `currency`, `name` and the buyer prefill, then opens Checkout.

3. **Verify** — after Checkout succeeds the browser posts
   `{"razorpayOrderId","razorpayPaymentId","razorpaySignature"}` to `POST /api/payments/razorpay/verify`. The backend
   checks `HMAC-SHA256(orderId + "|" + paymentId, keySecret)` in constant time, captures the payment if Razorpay has it
   only `authorized`, marks the order `PAID`, fulfils deferred work and records a `CHECKOUT_VERIFIED` event. A wrong
   signature is `400`; an unknown Razorpay order is `404`; a cancelled/refunded order is `409`.

4. **Webhook (recommended)** — configure `POST /api/payments/razorpay/webhook` in the Razorpay dashboard with
   `RAZORPAY_WEBHOOK_SECRET` and the events `payment.captured`, `order.paid`, `payment.failed` and `refund.processed`.
   The raw body is verified against `X-Razorpay-Signature`; after a valid signature the endpoint always answers `200`
   (`ok`) so Razorpay stops retrying. Unknown orders are ignored. Without the secret the endpoint answers `503`.

5. **Poll (fallback)** — `GET /api/payments/orders/{id}` returns the order and, while it is `PAYMENT_PENDING`, asks
   Razorpay for captured payments. The Angular page polls every 4 seconds for up to 5 minutes after the checkout
   window closes. Once the order is `PAID`, this endpoint also retries fulfilment (used for `LOCATION_INSIGHTS` when
   Tavily was temporarily unavailable).

6. **Cancel** — `POST /api/payments/orders/{id}/cancel` with `{"reason": "..."}` marks a pending order `CANCELLED`
   (payment status `CANCELLED`) and records who cancelled it. Razorpay orders cannot be deleted over MCP; they expire
   on their own and no money is captured. Cancelling a paid order is `409`. A pending order older than
   `learnai.payments.pending-ttl` (default 30 minutes) is marked `CANCELLED` with payment status `EXPIRED` on the next
   refresh/poll.

7. **Refund** — `POST /api/payments/orders/{id}/refund` requires `X-Admin-Key` equal to `LEARNAI_ADMIN_KEY` (`403`
   otherwise, `503` when no admin key is configured) and only works for a `PAID` order (`409` otherwise). It calls
   `create_refund` for the full amount, stores `payment.refundId`, marks the order `REFUNDED` and hides the service
   result again. Razorpay's `refund.processed` webhook does the same when refunds are issued from the dashboard.

8. **Audit** — every step appends to `payment_events` (`orderId`, `propertyId`, `service`, `type`, `message`,
   `reference`, `occurredAt`) and to the application log: `ORDER_CREATED`, `PAYMENT_START_FAILED`,
   `CHECKOUT_VERIFIED`, `CHECKOUT_SIGNATURE_INVALID`, `WEBHOOK_PAYMENT_CAPTURED`, `WEBHOOK_PAYMENT_FAILED`,
   `WEBHOOK_REFUND`, `WEBHOOK_INVALID_SIGNATURE`, `PAYMENT_AMOUNT_MISMATCH`, `PAYMENT_EXPIRED`, `CANCELLED`,
   `REFUNDED`, `FULFILMENT_FAILED` and `DUPLICATE_EVENT`. Read them with
   `GET /api/payments/orders/{id}/events`.

`status` values: `PAYMENT_PENDING`, `PAID`, `CANCELLED`, `REFUNDED`, `FAILED`; `REQUESTED` is reserved for an
asynchronous provider. Payment statuses: `CREATED`, `PAID`, `FAILED`, `CANCELLED`, `EXPIRED`, `REFUNDED`.

With `LEARNAI_PAYMENTS_MODE=simulated` no Razorpay order is created: the order is `PAID` immediately with
`payment.provider = "SIMULATED"`, the location report runs at order time, and refunds are recorded locally. The
WireMock demo and the unit tests use this mode.

Once `PAID`, the response is the same `PaidServiceOrder` with the service result filled in:

```json
{
  "id": "9a0c...",
  "propertyId": "urban-sale-1",
  "service": "CONTACT_UNLOCK",
  "amount": 199,
  "currency": "INR",
  "status": "PAID",
  "purchasedAt": "2026-11-19T09:15:00Z",
  "payment": {
    "provider": "RAZORPAY",
    "orderId": "order_R7uLw5FqXc9tYz",
    "paymentId": "pay_9xY...",
    "keyId": "rzp_test_...",
    "amountPaise": 19900,
    "currency": "INR",
    "status": "PAID",
    "checkoutName": "Dealer Free Properties",
    "createdAt": "2026-11-19T09:15:00Z",
    "expiresAt": "2026-11-19T09:45:00Z"
  },
  "sellerContact": "+91 98100 00001",
  "fullAddress": {
    "street": "12 MG Road, Flat 504, Lotus Residency",
    "locality": "Koregaon Park",
    "city": "Pune",
    "district": "Pune",
    "state": "Maharashtra",
    "postalCode": "411001",
    "country": "India"
  }
}
```

`CONTACT_UNLOCK` (₹199) returns `sellerContact` + `fullAddress`. It must not return
`surveyNumber`; if survey data is sold separately, add another service code.

`DOCUMENT_VERIFICATION` (₹499) returns a `VERIFIED` report (`reportUrl` is `null` until a report
storage/signing provider exists):

```json
"verification": {
  "status": "VERIFIED",
  "summary": "Title deed, 7/12 extract and tax receipts match the seller name. No encumbrance found.",
  "verifiedAt": "2026-11-19T09:21:00Z",
  "reportUrl": "https://example.com/reports/order-1.pdf"
}
```

`status` is `PENDING`, `VERIFIED` or `FAILED`. `reportUrl` should be a short-lived signed URL.

`SITE_VISIT` (₹199) returns:

```json
"meeting": {
  "scheduledAt": "2026-11-25T15:30:00+05:30",
  "mode": "ON_SITE",
  "place": "Main gate, Lotus Residency, Koregaon Park"
}
```

`mode` is `ON_SITE` or `VIDEO_CALL`. Confirm the slot with the seller before marking it scheduled.

`LOCATION_INSIGHTS` (₹799) runs live web searches (Tavily) for the listing's locality at order time and returns:

```json
"locationInsights": {
  "location": "Koregaon Park, Pune, Maharashtra, India",
  "generatedAt": "2026-11-21T16:20:00Z",
  "recommendation": "BUY",
  "suitabilityScore": 86,
  "summary": "Suitability score 86/100, verdict BUY ...",
  "kpis": [
    {
      "key": "transport",
      "label": "Transport and connectivity",
      "impact": "POSITIVE",
      "summary": "Pune Metro line 3 is approved with a station near the locality.",
      "sources": [
        {
          "title": "Metro line 3 approved",
          "url": "https://pune.gov.in/...",
          "snippet": "…",
          "publishedDate": "2026-11-01"
        }
      ]
    }
  ],
  "sources": [
    { "title": "Metro line 3 approved", "url": "https://pune.gov.in/...", "publishedDate": "2026-11-01" }
  ]
}
```

- KPI keys (weights in brackets): `transport` [3], `roads` [2], `water` [2], `power` [1], `education` [1],
  `healthcare` [1], `construction` [2], `governance` [3]. Each KPI runs one general query plus, for `transport`,
  `roads`, `water` and `governance`, one query restricted to `gov.in`/`nic.in`.
- `impact` is `POSITIVE`, `NEUTRAL`, `NEGATIVE` or `UNCERTAIN`. The score starts at 50, adds 3×weight per positive KPI
  and subtracts 4×weight per negative KPI, clamped to 5–95.
- `recommendation` is `BUY` for a `SALE` listing at score ≥ 65, `RENT` for a `RENT` listing at score ≥ 55, otherwise
  `HOLD`. A negative `roads` or `governance` KPI (acquisition, widening, stay order) always forces `HOLD`.
- Requires `TAVILY_API_KEY`; without it the endpoint answers `503` and no order is saved (buyers are not charged for a
  report that could not be produced). Tavily's free tier allows 1000 basic searches/month; one report uses up to 12.
- Gemini (`GEMINI_API_KEY`) rewrites the KPI and overall summaries. Without Gemini the report still returns the
  sources, a snippet-based KPI summary and the rule-based verdict.
- Snippets can be outdated or about a different project with a similar name. Show the sources and the
  "research, not investment advice" note, and never present a distance or date the sources do not state.
- Listing portals (MagicBricks, 99acres, Housing, NoBroker, OLX, …) are filtered out of the sources.
Orders are stored in the `property_service_orders` collection with buyer, property, service, amount,
status, timestamps and the `payment` block (Razorpay order/payment/refund ids, amount in paise, expiry). The
`payment_events` collection keeps the lifecycle audit. Signatures are checked locally; Razorpay webhooks and
verification/polling are idempotent, so a retried callback cannot release the service twice or charge twice.

Privacy and abuse notes:

- Never return full contact/address without a `PAID` order for that buyer and property.
- A paid unlock should reveal only that property, not all listings by the same seller.
- Rate-limit unlock attempts and audit who viewed which address.
- The public listing must keep coordinates (needed for map search) even though the street is hidden.

## WireMock demo data

`learningaiui/wiremock/` contains stubs for all of the above, served on port `8081`:

- `urban-sale-1`: Pune 2BHK, sale, video, unlocked paid-service samples
- `urban-rent-2`: Bengaluru 3BHK, rent with deposit
- `rural-sale-3`: Nashik grape farm, survey number present in storage but hidden by the response
- `rural-rent-4`: Karjat farmhouse, rent with deposit

Start it with `npm run mock:up` from `learningaiui`, then `npm run start:wiremock`.
