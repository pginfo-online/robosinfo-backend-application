# Robo Info Seller Panel

## Paths (Windows, PowerShell only, no WSL)
- Backend (source of truth): C:\Users\ADMIN\Desktop\roboinfo\roboinfobackend
- Admin panel (read-only reference): C:\Users\ADMIN\Desktop\roboinfo\roboadminpanel
- Seller frontend (new): C:\Users\ADMIN\Desktop\roboinfo\roboinfoseller
- Plan / progress file: C:\Users\ADMIN\Desktop\roboinfo\docs\SELLER_PLAN.md

## Stack
- Backend: whatever the repo actually uses (expected: Java 21, Spring Boot 3.x, JPA, PostgreSQL, Flyway, Redis, JWT, Maven). Check pom.xml, don't assume.
- Frontend: Next.js App Router, TypeScript strict, Tailwind, TanStack Query + Table, React Hook Form + Zod, shadcn/ui, Lucide. No other deps without reason.
- Feature folders: src/features/<module>/{api,components,hooks,schemas,types}. One API client in src/lib/api.ts.

## Non-negotiable rules
1. Backend enforces everything. Seller identity comes from the JWT/security context, never from request params or bodies. Every seller endpoint checks ownership; return 404 for resources that aren't the seller's.
2. Never invent endpoints or fields. If the backend lacks something, add it (controller → service → repo → DTO, Bean Validation, @Transactional, Flyway migration) or mark the feature unsupported. Don't fake it in the UI.
3. No mock or fabricated data, no fake success states, no buttons that do nothing.
4. Money uses BigDecimal (backend) and strings or minor units (frontend). No authoritative financial or inventory math in the frontend.
5. Multi-seller orders: use the existing order/sub-order/order-item model and scope to the seller's items only.
6. Don't break existing admin or customer flows. Don't modify the admin panel. Never edit an applied Flyway migration; add a new one.
7. No hardcoded secrets; use .env.local and .env.example.
8. Don't claim tests pass without running them.

## Known backend pitfalls (found while fixing the admin panel)
- Postgres `jsonb`/`inet` columns mapped to `String` need `@JdbcTypeCode(SqlTypes.JSON)` / a `@ColumnTransformer` cast, or inserts fail with "is of type jsonb but expression is of type character varying".
- Optional String params used inside `LOWER()/UPPER()/CONCAT()` in JPQL need `CAST(:p AS string)`, or a null value is typed `bytea` and the query fails.
- A `@Transactional(readOnly = true)` method must not write (login used to silently drop refresh tokens).
- The database in `roboinfobackend/.env` is the live Supabase instance; clean up any test data you create.

## Design tokens (grey and white, no gold)
bg #F5F6F7 · surface/sidebar #FFFFFF · text #202124 / #60656D / #9298A1
border #E5E7EB / #D1D5DB · input border #D7DADE · focus #6B7280
btn-primary #292D32 / #FFF · btn-secondary #F3F4F6 / #30343A · hover #ECEEF1
Status colors muted green/amber/red/blue only. Font: Inter, with tabular-nums for numbers.
White cards, 1px borders, soft shadow, rounded-lg. No gradients, glass or neon.
Layout: white sidebar (collapsible; drawer on mobile), white header with bottom border.
Tables become card lists below 768px.

## Working efficiently
- Use grep/glob to find things; read only the files you need, and don't re-read them.
- Use Explore subagents for broad repo sweeps; bring back only conclusions.
- Keep docs/SELLER_PLAN.md updated (endpoint matrix + gaps + module status). It is the single source of progress. No other docs unless asked.
- Build each module end-to-end (backend gap → API hooks → UI → test) before starting the next.
- Verify with: `mvn -q test` (backend) and `npm run typecheck; npm run lint; npm run build` (frontend).
