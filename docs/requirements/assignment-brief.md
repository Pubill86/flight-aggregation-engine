# Original Assignment Brief

This is the brief as given by the hiring team. `project-specification.md` is the
expanded master specification derived from it. Where the two disagree, this brief
is the authority on *what* is required; the specification refines *how*.

## 1. Business Context & Objective

As an Online Travel Agency (OTA), our core value proposition is finding the best
flights across multiple global distribution networks. You are tasked with building
a Flight Aggregation & Cache Optimization System. The application must ingest,
process, deduplicate, and display flight itineraries sourced from three distinct
external Global Distribution Systems (GDS Providers: Mock-Alpha, Mock-Beta, and
Mock-Gamma).

## 2. Core Functional Requirements

- **Multi-Provider Integration:** an ingestion layer that queries all 3 mock APIs
  simultaneously. Each provider returns data in a different legacy structure
  (Alpha: raw JSON lists, Beta: deeply nested XML, Gamma: comma-separated string
  streams).
- **Aggregation & Deduplication:** identify identical itineraries (same airline,
  flight numbers, connections, and departure times) offered by different
  providers. The core domain selects the cheapest option, applies a default 5% OTA
  operational markup, and filters out dead legs or invalid connections.
- **High-Volume Optimization:** handle an inventory profile of 100,000 to
  1,000,000 flight combinations daily.
- **Search API & Frontend:** a clean search API with high-performance filtering
  (Origin, Destination, Max Price, Carrier) using an optimized pagination strategy
  (justify Keyset vs. Offset in the documentation), and a frontend dashboard to
  search, filter, and visualize itineraries in real time.

## 3. Technical Constraints & Architecture

- **Clean Architecture / DDD:** core domain business rules isolated entirely from
  third-party frameworks, network clients, and database components.
- **Resiliency:** mock provider APIs have artificial latencies (100 ms – 5000 ms)
  and occasional HTTP 500 errors. Aggregation must not block or fail entirely if
  one provider drops out.
- **Dockerization:** the complete stack (Backend, Frontend, Database/Cache layer)
  must boot with a single command: `docker compose up --build`.
