# user-service

Identity and social graph for SadaFM: **profiles, the language matrix, language-exchange matchmaking, follows and blocks.**
The [live-communication-service](https://github.com/Melkabli05/SadaFM-live-communication-service) holds only ephemeral room state and bare user UUIDs; this service is where
a UUID becomes a name, an avatar, the languages someone speaks and the people they follow.
Java 25 · Micronaut 5 · PostgreSQL · Redis.

Live at https://sadafm-user-service.onrender.com.

The other SadaFM repos: [SadaFM-frontend](https://github.com/Melkabli05/SadaFM-frontend) (Angular client, deployed to sadafm.com) and [SadaFM-live-communication-service](https://github.com/Melkabli05/SadaFM-live-communication-service) (real-time voice rooms).

## Structure

```text
src/main/java/com/SadaFM/userservice/
├── config/        UserConstants, UserProperties, ProblemType (RFC 9457 problems), UserIdClaimValidator
├── controller/    UserProfileController, SocialGraphController (+ @CurrentUser)
├── service/       UserService, LanguageService, SocialGraphService; impl/ with their implementations and CacheSyncListener
├── repository/    UserRepository, UserLanguageRepository, FollowRepository, BlockRepository (JDBC);
│                  UserRedisRepository (profile hashes), SocialGraphRedisRepository (follow sorted sets)
├── domain/        entity/ (User, UserLanguage), enums/, event/, model/
└── dto/           request/, response/ and ApiMapper (Micronaut @Mapper)
src/main/resources/  application.yml (+ cloud), db/migration/
```

`ArchitectureTest` enforces the shape (20 rules, on our own code, not Micronaut's generated classes):

- **Layering:** controller -> service -> repository -> domain, never upwards; `config` depends on nothing of ours; no package cycles; only service
  interfaces are used outside `service/impl`.
- **Placement and names:** controllers are `*Controller`, package-private and `@Secured`; service interfaces are `*Service` and `@Validated`;
  implementations are package-private; repositories are `*Repository`; `@MappedEntity` classes live in `domain/entity`; DTOs are records named
  `*Request` / `*Response` in `dto/request` / `dto/response`.
- **Hygiene:** constructor injection only, no `System.out`, no `java.util.logging`.

## How it works

**PostgreSQL is the source of truth; Redis only makes reads fast.** Tables live in the `user_service` schema (the Neon database is shared with the
live communication service): `users`, `user_languages`, `follows`, `blocks`.

- **Profile cache.** A profile is a Redis hash `user:profile:{id}` (24 h). `POST /users/batch` resolves a whole room (up to 500 ids) with one pipelined
  Redis read and one query for whatever was missing. A write goes to PostgreSQL in a transaction; after the commit the new profile is stored in Redis
  and a message `{"type":"USER_PROFILE_UPDATED","userId":...,"version":...}` is published on the Redis channel `user-events`, so other services can drop
  what they cached. The store is a small Lua script (`UserRedisRepository.PUT_IF_NEWER`): a slow reader that loaded an old profile can never overwrite a newer one. If Redis is
  down, reads fall back to PostgreSQL.
- **Follow graph.** `user:following:{id}` and `user:followers:{id}` are sorted sets (member = other user, score = follow time). "Does A follow B" is a
  `ZSCORE`, a count is a `ZCARD`, a page is a `ZREVRANGE`. A set is built from PostgreSQL on first use, in chunks, into a temporary key that is renamed
  into place, so it is either complete or absent; a follow is added only to a set that exists. Sets expire after 6 h and are rebuilt on demand.
- **Matchmaking.** `GET /users/matchmaking` returns users who are *native* in **any** language you are learning and *learning* **any** language you
  speak, minus anyone blocked either way, newest first, keyset-paginated. Each person is listed once however many languages they share. Naming
  `nativeLang` or `learningLang` narrows that side to the one language. The lists are a handful of languages (`IN (?, ?)`), which costs the same as the
  single-language query (about 10 ms on a generic plan, 1-2 ms on a custom one, 500k users); an `= ANY(array)` form planned four times worse.

## Performance

Measured, not guessed: the queries were run under `EXPLAIN (ANALYZE, BUFFERS)` on a throwaway PostgreSQL 18 holding 500k users, 1.2M language
rows, 220k blocks and 1.6M follows (`perf/` has the seed and the scripts), and the Redis traffic was counted per request.

**Database** (page of 20, one viewer, warm cache):

| Query | Before | After | What changed |
| --- | --- | --- | --- |
| Matchmaking, first page (13.7k matching users) | 148 ms | 4 ms | `idx_users_active_newest`: walk active users newest-first and probe their two language rows, stopping at the page. Before, the planner found **every** match, joined and sorted them all, and kept 21, so a page cost the number of matches |
| Matchmaking, deep page | 19 ms | 1.8 ms | same index; the keyset cursor `(created_at, id) < (?, ?)` is now a range on it |
| Matchmaking, rare pair (4.5k matches) | 25-34 ms | 22 ms | no regression: the planner still prefers the selective side |
| Search by handle, common prefix | 100 ms | 0.08 ms | a C-collated index and a **range** (`>= 'sa' AND < 'sa<max>'`) instead of `LIKE`, ordered by the same expression |
| Search by handle, prefix nobody has, generic prepared plan | 299 ms (full scan) | 0.03 ms | a bind-parameter `LIKE` cannot be a range in a generic plan; a range predicate can |
| Search by display name | 14 ms | 0.09 ms | index on `(lower(display_name) COLLATE "C", id)` |
| Rebuild a popular account's followers (1000-row chunk) | 21 ms | 0.3-1.4 ms | `(following_id, created_at DESC, follower_id DESC)` makes it an index-only scan |

Search runs as two index ranges that stop after one page (handle matches first, then display names), so its cost is the page and not the number
of matches. PostgreSQL never switched these statements to a generic plan in a varied run (`perf/04-plan-cache.sql`), so matchmaking keeps its fast
custom plans without driver tricks.

**Redis round trips** (what a request waits on over the network; counted by `PerformanceBudgetTest`, which fails if one regresses):

| Request | Before | After |
| --- | --- | --- |
| A profile's counts and follow flags | 7, one after another | 1 |
| A page of followers | 5 | 2 (the page and its size, then the profiles of the page) |
| Following someone already followed | 4 + a SQL query | 1 |
| Following someone new | 7 | 3 |
| Resolving a room of 200 people, cold cache | 200 script calls, one at a time | 1 (the script is loaded once and called by digest) |
| Resolving a room, warm cache | 1 | 1 |

How: a loaded set holds a marker, so "is it cached" is `ZCARD > 0` and needs no `EXISTS`; independent commands are sent together on the one
shared connection and awaited once (never by turning auto-flush off, which is unsafe on a shared connection); existence checks run only on the
cold path, because a cached set already proves the user exists; a rebuild streams its chunks to Redis without waiting for each.

The image also runs with `-XX:+UseCompactObjectHeaders`, which shrinks every object on a small instance.

## API (under `/api/v1/users`)

Every call needs `Authorization: Bearer <Auth0 access token>`; `me` is the user that token names (its user-id claim, a UUID, the same id the live
communication service uses). See [Authentication](#authentication-auth0).
Errors are RFC 9457 `application/problem+json` with a stable `type` such as `urn:SadaFM:user:problem:username-taken`.

| Method & path | Purpose |
| --- | --- |
| `POST /me` / `GET /me` / `PATCH /me` | Create your profile (once; the country is optional) / read / partial update (`""` clears `bio` and `avatarUrl`; the username is fixed). `avatarUrl` is an `https` URL or a path of the front end such as `/avatars/avatar-03.svg`. Both writes take `learningLanguages: [{languageCode, proficiencyLevel}]` (see below), and every profile response lists `nativeLanguages` and `learningLanguages` |
| `DELETE /me` | Deletes your account for good: the profile, your languages, every follow to or from you and every block by or against you go with it (the database cascades), other people's follower and following numbers are corrected, and the cached copies are dropped and `USER_DELETED` is announced on `user-events`. Idempotent, `204`; you can sign up again. It does not delete the Auth0 identity (that needs the Management API) |
| `GET /{id}` | Any user's profile, with their languages (`/batch` summaries stay light: no languages, no extra query) |
| `POST /batch` `{ids}` | Summaries (name, avatar, country, language) for up to 500 ids, in the order asked; unknown ids are left out |
| `GET /search?q=&size=` | Username or display-name prefix, handle matches first; never yourself, suspended users, or anyone blocked either way |
| `GET /matchmaking?nativeLang=&learningLang=&size=&afterCreatedAt=&afterId=` | Language-exchange partners; the languages default to yours |
| `GET /me/languages`, `GET /{id}/languages` | The matrix: native languages and learning languages with levels |
| `POST /me/languages` `{languageCode, languageType, proficiencyLevel}` / `DELETE /me/languages/{code}` | List a language (or change a level) / remove one (not your primary native language) |
| `POST /{id}/follow` / `DELETE /{id}/follow` | Idempotent, `204` |
| `GET /{id}/followers`, `GET /{id}/following` `?page=&size=` | Newest follow first, with `total` |
| `GET /{id}/social` | `followerCount`, `followingCount`, and `followedByMe` / `followsMe` |
| `POST /{id}/block` / `DELETE /{id}/block` / `GET /me/blocks` | A block removes follows both ways and forbids new ones |

**A profile and its languages are written together.** `learningLanguages` on `POST /me` saves them with the profile; on `PATCH /me` it **replaces** the
whole list of languages being learned (absent leaves it alone, `[]` clears it), in the same transaction as the rest of the change: a request that fails
(too many languages, the native language listed as learning) changes nothing. A language can move between native and learning in one save: naming a
language you had as native in `learningLanguages` turns it into a learning one, which `POST /me/languages` refuses with `409`. The primary native
language can never be in the list. The two single-language endpoints below remain for small edits.

A language is native *or* learning for a user, never both. Following is capped (`user.max-following`, default 5000) and so is the matrix
(`user.max-languages`, default 20).

### Deleting an account: the rules

`DELETE /me` is the person's own act, for good, and these are the rules it follows (each has a test in `AccountDeletionApiTest`, and the room side in
the live-communication service's `UserEventsTest`):

- **Whose.** Only the caller's own account; nobody else's can be named. Signed in is required. Being `SUSPENDED` does not stop it: people may always
  leave.
- **Idempotent.** Asking again, or for an account that is already gone or never existed, is `204` and changes nothing. Two requests at once end in the
  same place.
- **What goes.** The profile, every language entry, every follow to or from the person and every block by or against them: one transaction, the
  database cascades, and nothing is left half-deleted if it fails (the request fails and the account stays).
- **Other people's numbers.** Followers and following counts of everyone who was connected are corrected: their cached follow graphs are dropped
  and rebuilt on demand, and the person's cached profile is removed, after the commit (a Redis failure is logged and the caches expire by
  themselves; a profile cached for up to `user.profile-cache-ttl` could be read until then).
- **Discovery.** Gone from search and matchmaking at once (both read PostgreSQL).
- **Rooms.** Announced as `USER_DELETED` on `user-events`; the live-communication service hands each room they host to whoever has been on its stage
  longest (or closes it when nobody is), takes them out of every room they are in, and erases the rooms they hosted. Best effort: pub/sub keeps no
  messages.
- **Signing up again.** Allowed at once, with a fresh profile and nothing carried over (no follows, no blocks, no languages). The handle is released
  with the account and can be taken by anyone, the person included. Blocks do not survive: someone who blocked them, or whom they blocked, is no
  longer protected from a new account.
- **Not covered.** The Auth0 identity is not deleted (the Management API is needed); a token issued before the deletion keeps working against the
  other service until it expires, which only matters to a client that ignores the sign-out that follows the deletion.

## Running

Needs JDK 25 and Docker; PostgreSQL and Redis are started by Micronaut Test Resources for `./gradlew run` and `./gradlew test`.

```bash
export AUTH0_DOMAIN=your-tenant.eu.auth0.com      # your Auth0 tenant, without https://
export AUTH0_AUDIENCE=https://api.jtalk.app   # the Auth0 API identifier (it still carries the old JTalk name — renaming it is a separate migration, and the token's audience must match it exactly)
./gradlew run
./gradlew test                                   # needs no Auth0: the tests run a fake tenant (support/FakeAuth0)
```

Deployed: set `DATASOURCES_DEFAULT_URL/_USERNAME/_PASSWORD`, `REDIS_URI`, `AUTH0_DOMAIN` and `AUTH0_AUDIENCE`. The Docker image runs with the `cloud` profile
(`application-cloud.yml`: Neon and Upstash, hardcoded like the live service's, so those credentials are public; rotate them if misused). The Upstash
Redis is shared with the live communication service; this service only uses keys that start with `user:`. `render.yaml` is the Render blueprint.

## Authentication (Auth0)

Users log in with Auth0 (the Angular app uses Authorization Code with PKCE, e.g. `@auth0/auth0-angular`, and asks for an access token for this
API's audience). This service never sees a password and issues nothing: Micronaut Security checks each token's **RS256 signature against the tenant's
published keys** (JWKS, fetched and cached for you), its **issuer**, its **audience** and its **expiry**, all from `application.yml`. A token signed any
other way, including an HS256 one, is refused.

Auth0's `sub` (`auth0|64f...`) is not a UUID, but a user is a UUID here and in the live communication service. So the user's UUID travels in a
**custom claim** (`https://sadafm.app/user_id`, configurable with `AUTH0_USER_ID_CLAIM`), which Micronaut Security uses as the caller's name
(`micronaut.security.token.name-key`); a token without it, or with something that is not a UUID, is a 401.

One-time setup in the Auth0 dashboard:

1. **APIs > Create API**: name it, set the identifier (this is `AUTH0_AUDIENCE`, `https://api.jtalk.app` — it still carries the old JTalk name; keep it, the token's audience must match it exactly), signing algorithm **RS256**.
2. **Applications > Create Application > Single Page Application** for the Angular app; add its URLs (`http://localhost:4200` and the deployed one) to
   Allowed Callback URLs, Allowed Logout URLs and Allowed Web Origins.
3. **Actions > Library > Build Custom > Login / Post Login**, add the Action below to the Login flow. It gives each user one stable UUID and puts it
   in the access token:

   ```js
   exports.onExecutePostLogin = async (event, api) => {
     // jtalk_id is intentional: existing users' UUIDs live under this key — do not rename it.
     let id = event.user.app_metadata.jtalk_id;
     if (!id) {
       id = require('crypto').randomUUID();
       api.user.setAppMetadata('jtalk_id', id);
     }
     api.accessToken.setCustomClaim('https://sadafm.app/user_id', id);
   };
   ```

4. Set `AUTH0_DOMAIN` and `AUTH0_AUDIENCE` (Render asks for both). The live communication service needs the same two settings and the same claim to
   accept the same tokens.

A new user's first call is `POST /api/v1/users/me`, which creates their profile; until then `GET /api/v1/users/me` is a 404, which is the frontend's
cue to show "create your profile".

## Built-in first

Everything the framework provides is used as is: Micronaut Data (declarative JDBC repositories, `@DateCreated`/`@DateUpdated`, derived queries,
DTO projections), Security JWT, Validation, Problem JSON, Flyway, `@ConfigurationProperties`, `@TransactionalEventListener`, `@Mapper`, health
endpoints. The custom code that remains has no built-in equivalent:

- **Pipelined profile reads and the "never overwrite a newer profile" write** (`UserRedisRepository`): Micronaut Cache does one `GET` per key and
  cannot refuse an older value, so a full room would cost one round trip per participant.
- **The follow sorted sets** (`SocialGraphRedisRepository`) and the **pub/sub announcement**: Micronaut has no abstraction over either.
- **`@CurrentUser`**: Micronaut binds the `Principal` itself, whose name is a string; every endpoint needs it as a `UUID`, so one binder converts it instead of each of the 14 endpoints doing it.
- **`Violations`**: Micronaut Data has no exception type for a unique-constraint violation, so two simultaneous sign-ups still end in a 409.

## Known limits

- **The Auth0 tenant is not part of this repository.** Until the API, the application and the Action above exist, no token validates. There is no
  "security off" mode: to call the API locally, log in through the Angular app (`http://localhost:4200` is an allowed origin).
- **A very large follower list is rebuilt in full** (in chunks) when its Redis set is missing, and costs memory in proportion. Following is capped,
  followers are not.
- **A follow made while that user's set is being rebuilt can be missing from it** until the set expires (6 h) or any block drops it.
- **A Redis failure after a database commit is only logged**: the cached profile can stay stale until it expires (24 h). Follow sets are dropped instead.
- **Search is by prefix** (username or display name), not fuzzy; it compares bytes, so letters with accents or other cases only match when typed the same way (display names are compared lowercased).
- Several instances have not been exercised; nothing here is instance-local.
