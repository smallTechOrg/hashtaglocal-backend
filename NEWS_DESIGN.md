# News: design

News shows people the few things happening in a locality that change what they do: a closed road, a
power cut, a festival that brings crowds, a new government service. Everything else is left out.

A **locality** is whatever the app has a hashtag for: a country, a region, a city or an area inside one.
It must work for all of India, so nothing is set up per locality: every one of them uses the same
searches and the same brief, and adding one is a single click in Ops.

Two rules decide every trade-off below:

1. **Nothing wrong is shown.**
2. **Nothing important is missed.**

Linear: SMA-282. Search comes from router0's `POST /v1/search` (SMA-284).

## 1. How a story gets into the app

```
news_searches ──> router0 /v1/search ──> new pages only ──> filter (AI) ──> checks (code) ──> Ops ──> app
```

Once a day, for each locality that is on:

1. **Search.** Run the common searches with the locality's name in them, and get the page text.
   #local does not know or care which provider answered; that is router0's job.
2. **Skip what was seen.** A page that was already read for this locality, or that Ops added, is not read
   again, unless it was dropped on a short extract and its full text is there now.
3. **Filter.** One AI call per new page answers fixed questions: what happens, where, who is affected,
   from when until when, and is it one of the stories we already have. Then it decides: `KEEP`, `DROP`
   or `UNSURE`.
4. **Check.** Code checks the answer (section 3). A failed check turns `KEEP` into `UNSURE`.
5. **Review.** Ops approves every story before it is public. `UNSURE` ones carry a note saying why.
6. **Expire.** A story leaves the app after its last day.

**One list of searches**, kept in Ops → News → Setup and grouped by category. `{locality}` stands for the
name: "{locality} road closed traffic diversion". For an area inside a city it becomes "Koramangala
Bengaluru", because the name alone is often not unique. Three kinds work together, found by comparing
real results with a week of the papers' own feeds: the national papers that cover many cities (nearly
every result fits), topics on the whole web for the last week, and the last day only for what is useful
at once (tomorrow's power cuts drown in a week-long search).

Tried on 30 December 2026 and left out: names of local bodies ("BWSSB"), because "water supply
disruption" finds as much, and searches in the local language, because the English ones already bring the
local-language pages that matter (the same power cut, from a Kannada site) while the others brought
almost nothing in Tamil, Marathi, Hindi, Bengali and Telugu.

Nothing is thrown away silently: dropped pages stay in Ops with the reason, and Ops can bring a story
back. That is how we find what the filter wrongly left out. A story without a headline, a summary or a
hashtag has to be completed first, so neither the paper's own title nor the filter's notes ever become
public.

## 2. Hashtags are strict

A story is filed under the hashtag it is about, and only that one.

- `#bengaluru`: matters to the city as a whole (main roads, metro lines, the airport, citywide power or
  water, big festivals, government services). What hits several neighbourhoods at once, such as a power
  cut in Fraser Town, Cox Town and Benson Town, counts too: no single hashtag fits, and it would be lost.
- `#koramangala`: matters mostly to people who live in or go to Koramangala, including any of its blocks.
- `#india`: is the same all over the country or in many of its states, such as a tax deadline, a national
  strike, fog that stops trains across the north, or a pilgrimage that people come to from everywhere
  (Sabarimala). What happens in one city is that city's news, however
  big it is there. What is the same everywhere in India is not repeated under each city.

**Every locality has exactly one run that covers it:** its own if its news is on, otherwise that of the
nearest larger locality whose news is on (`NewsCoverage`). That run finds its stories, compares new pages
with them and looks for changes, also for the ones Ops adds by hand. So when a run finds something about
one smaller place ("only Koramangala", or for `#india` "only Mysuru"):

- The app has that locality inside this one, and this run covers it: it goes to Ops under its hashtag.
- Another run covers it: dropped here ("the news for #mysuru covers it"), or it would come up twice.
- The app has no such locality inside this one: dropped, "Only about Koramangala", without a hashtag, so
  Ops cannot show it to the wrong people by one click. The same name elsewhere does not count: a water cut
  in Bengaluru's Gandhinagar is not news for Gandhinagar in Gujarat.

Names match without regard to spaces, hyphens and accents ("Pimpri Chinchwad", `#pimpri-chinchwad`).

When no locality around it has its news on, nobody looks after a story that Ops adds: it stays until its
last day. With `#india` on, every locality that has a parent is covered.

A state has no hashtag of its own today. So what happens in a whole state and is felt in a city, such as a
bus strike, is news of that city.

`#india` lists the stories of every place, as it already does for issues and events. Each story shows
its own hashtag.

## 3. The filter

`NewsFilter` sends the rules and the brief as the system prompt. Both are the same for every locality,
except for what counts as "the whole place": that differs between a country and anything inside one. The
page, the current stories and Ops' latest corrections, which all hold words from web pages, are data
(escaped, inside tags, never instructions). The reply is one JSON object. The facts come before the
verdict, so the verdict is based on them.

`NewsChecks` then applies rules that must not depend on the AI:

| Check | Result |
|---|---|
| The headline or summary is missing | `UNSURE` |
| No quoted proof, or a quote is not in the page text | `UNSURE` |
| Our text names a day that is neither in the page nor the story's first or last day (pages in our script only) | `UNSURE` |
| It ends before it starts | `UNSURE` |
| Posted by a social media account that is not marked official | `UNSURE` |
| The page text was not available, only a short extract | `UNSURE` |
| The wording repeats a whole phrase from the page (12 words, names and dates aside) | `UNSURE` |
| It is only about one part of the locality, but that part is not named | `UNSURE` |
| The last day has passed | `DROP` |
| About another place, or only about a smaller one that another run covers or that has no hashtag | `DROP` |

A page with news about a current story is never dropped: "the road has reopened" is over, but Ops must
see it, or the old story stays in the app. It reaches Ops as `UNSURE` with the reason.

A search result gives the day of publishing in UTC, which can be one day early in India. So a date that
rests only on "tomorrow" makes the story `UNSURE`.

**Same story, once.** The AI sees the locality's current stories and says when a page is about one of
them. Normally the page is stored as a `DUPLICATE` and only adds a source: publicly, only if it passed
every check and was there when Ops approved the story.

**Updates.** Only when a reader of the old story would now do the wrong thing (a closure is extended,
cancelled or over) does the page become a new story that points to the old one (`replaces_id`). Nothing
happens to the old one until Ops decides. A page published before the old story's page is never an
update, because pages are not read in the order they came out:

- Ops sees the update with the old version next to it; an old version still waiting is not listed twice.
- Approving a version retires every other one, so two versions are never public together.
- Rejecting an update changes nothing while another version is public or waiting. If none is, the one
  that was public last waits again, so a true story is never lost with a wrong update.

**Follow-ups.** Stories that run for days are searched again by headline every three days (at most five
per run), so an extension or an early end is noticed.

**It learns from Ops.** The latest corrections (a story rejected with a note, a dropped page brought
back) go into the next prompts as examples. What Ops decides for one locality teaches the filter for all; the
prompt says which one it was. A rejection without a note teaches nothing: with eight real ones in the prompt, recall on the labelled
pages fell from 1.00 to 0.9, because the filter took "duplicate" or "no date" for "unwanted topic". A
story that was public and is taken down, or is rejected after its last day, teaches nothing either: it may
have been right. Waiting stories leave the queue by themselves after their last day.

**Changes are measured.** `src/test/resources/news/labelled.yaml` holds made-up pages with the right
answer, for a city, a country and an area inside a city. `NewsFilterLiveTest` runs them against the real
AI and fails below 90% precision or recall. Run it before changing the prompt or the model:

```
NEWS_FILTER_LIVE=1 ./gradlew test --tests '*NewsFilterLiveTest'
```

## 4. Data

| Table | One row per | Holds |
|---|---|---|
| `news_localities` | locality with news | on/off, how its last run went |
| `news_searches` | search, for every locality | category, query with `{locality}`, optional list of sites, period (last day or week), on/off, last run |
| `news_settings` | (one row) | the brief: what belongs in the news and what does not |
| `news_sources` | website or social media account | name, `official`, `show_in_app` |
| `news_stories` | page read for a locality | our headline and summary, category, place, dates, verdict, reason, status |

`V19__news.sql` and `V20__news_more_searches.sql` had searches and a brief per hashtag ("channels");
`V21__news_localities.sql` makes them common. All have run on staging, so they must not be edited;
changes go into the next free number. V18 belongs to pull request #183, so later ones may run first:
`spring.flyway.out-of-order` is on until V18 has run everywhere.

`news_stories.status`:

| Status | Meaning |
|---|---|
| `PENDING` | waits for Ops (verdict `KEEP` or `UNSURE`) |
| `APPROVED` | public until `show_until` |
| `REJECTED` | Ops said no |
| `DROPPED` | the filter said no; Ops can bring it back |
| `DUPLICATE` | another page about `duplicate_of_id` |
| `REPLACED` | a newer version was approved |

`show_until` is the last day of the event. With no known end it is seven days after the start (or after
the day we found it). Ops can change it.

**Copyright.** We store and show our own headline and short summary, the source's name and the
link. The page text is never stored. Short quotes used as proof are stored for Ops only. `show_in_app`
turns a source off everywhere at once, for example when a publisher objects.

## 5. API

Public, no login:

```
GET /api/v1/news?hashtag=bengaluru
{"data": {"news": [{
  "id": 12,
  "headline": "Airport road diversions until 21 March",
  "summary": "…one or two short sentences…",
  "category": "TRAFFIC",
  "place": "Ballari Road",
  "starts_on": "2026-12-28", "ends_on": "2027-03-21",   // either may be null
  "published_on": "2026-12-28",                           // may be null
  "hashtags": ["#bengaluru", "#india"],                   // its own hashtag first
  "sources": [{"name": "The Hindu", "url": "https://…"}]  // at least one; the first is the main one
}]}}
```

`hashtag` works with or without `#`, in any case. Empty or `india` lists every place. Newest first. Only
approved stories that have not expired and have at least one source with `show_in_app`.

`category` is one of `TRAFFIC`, `TRANSPORT`, `POWER`, `WATER`, `WORKS`, `SERVICE`, `FESTIVAL`, `WEATHER`,
`SAFETY`, `OTHER`. Clients show an unknown value as "Other".

Ops (`ROLE_ADMIN`; plain JSON, no `data` wrapper; errors are `{"message": …}`, except for a missing or
too long field, which gets the app's usual `{"error": {"message", "errors"}}`):

```
GET  /admin/news/stories?status=PENDING&page=0&size=50   {"stories": [...], "total": 3}
POST /admin/news/stories                                  add a story the search missed (approved at once)
PUT  /admin/news/stories/{id}                             edit headline, summary, category, hashtag, place, dates; returns the story
POST /admin/news/stories/{id}/approve                     from any status except REPLACED; 409 says what to complete first
POST /admin/news/stories/{id}/reject    {"note": "…"}     from any status except REPLACED
GET  /admin/news/setup                                    {"brief", "searches": [...], "localities": [...]}
PUT  /admin/news/brief                  {"brief"}
POST /admin/news/searches               {"category", "query", "sites": [], "period": "DAY"|"WEEK", "enabled"}
PATCH /admin/news/searches/{id}         DELETE /admin/news/searches/{id}
GET  /admin/news/localities/available                     the app's localities that have no news yet
POST /admin/news/localities             {"locality_id"}
PATCH /admin/news/localities/{id}       {"enabled"}
POST /admin/news/localities/{id}/run                      runs now, answers when done; 409 when a run is going on
GET  /admin/news/sources
PATCH /admin/news/sources/{id}          {"name", "official", "show_in_app"}
```

## 6. Running it

Cloud Scheduler calls `POST /jobs/news` every half hour in the morning (the schedule lives in
smallTechOrg/infra). Each call takes the localities that did not run yet that day, the one that waited
longest first; when all are done it does nothing. In-process runs are off unless `NEWS_CRON` is set, so a
developer's machine never spends search credits by itself.

News needs no new key: search and AI both use `ROUTER0_API_KEY`. If that router0 token has a list of
allowed models, `web-search` must be on it.

A call starts a locality in its first 10 minutes only, starts no search or page after 25, and reads at
most 120 pages per locality. The first run of a locality takes about 15 minutes, a daily one about 5, so
twelve calls serve about 35 localities. For more, widen the schedule first; then read pages in parallel.

After a rate limit or a short outage a run waits and goes on; a page whose AI call failed is tried once
more at the end, and a failed search once more at once. A page that was still not read is not stored, so
the next run reads it if a search finds it again (nearly always: most searches look back a week, only the
last-day ones do not).

**When the search or the AI stops working,** the locality's status is `error`, the other localities wait
for the next call, and `POST /jobs/news` answers 500, so the scheduler's alert goes out; Ops → News → Setup
shows why. A locality with an `error` is tried again two hours later, which also reads the pages that were
left. Searches cost money, so each call first asks the AI for one word, and makes none while it is down.

Now and then, compare a run with an ordinary web search for that week's news of the same locality. The filter can only
judge what a search brings in: the first check found no search for trains, voter lists or health.

Cost for one locality: 17 searches a day plus up to five follow-ups, at most 660 search credits a month, and
one AI call per new page (about 0.1 US cents with Claude Haiku 5.5, 1.5 with Sonnet 5.5). Tavily's free
plan has 1,000 credits a month, so only production runs on a schedule; on staging, press "Run now" in Ops.

The filter uses the model set in Ops → AI Provider, like every other AI feature. Haiku and Sonnet both
pass the labelled pages; Haiku more often calls extra detail an update. Run `NewsFilterLiveTest` with
`ROUTER0_MODEL` before choosing another one.

## 7. Left out on purpose

- Publishing without Ops. Worth adding once the numbers from real reviews show it is safe.
- Searches or a brief for one locality only. If one ever needs it, first look for a common search that
  helps the others as well.
- A separate name to search for. Some names are shared ("Patan", "Hawai"); the filter drops the pages about
  the other place, so only credits are lost.
- Reading a page again when it changes at the same address. The follow-up search finds newer pages.
- Notifications, images and comments on news.
