import { Star } from "lucide-react";
import type { Host } from "@/api/hosting";
import { Bars } from "@/components/ui/Bars";
import { Tile } from "@/components/ui/Tile";
import { tagWords } from "@/lib/rating-tags";

/** How many of each kind of tag the card shows, most tapped first. */
const GOOD_SHOWN = 3;
const PROBLEMS_SHOWN = 2;

/**
 * What renters said about this laptop (ADR 0028): the average with "from 20+ ratings", how many gave each number of
 * stars, and the quick tags tapped most, good ones first. Every figure is over the last 90 days, worked out once a day and
 * rounded down to a multiple of 5, and nothing shows below 5 ratings, so no one renter's stars, words or name can be
 * picked out. It comes with the laptop, so it arrives with the page and moves nothing.
 */
export function RatingsCard({ host }: { host: Host }) {
  const rating = host.rating;
  return (
    <Tile
      as="section"
      aria-labelledby="ratings-title"
      className="flex flex-col gap-2"
      data-testid="ratings-card"
    >
      <h2 id="ratings-title" className="text-section">
        Ratings
      </h2>
      {rating ? (
        <>
          <div className="flex flex-wrap items-end gap-x-10 gap-y-4">
            <p className="flex items-center gap-2 pb-4">
              <Star
                aria-hidden="true"
                className="size-5 text-warning"
                fill="currentColor"
                strokeWidth={1.75}
              />
              <span className="text-card font-semibold tabular">
                <span className="sr-only">Rated </span>
                {rating.averageStars.toFixed(1)}
                <span className="sr-only"> out of 5</span>
              </span>{" "}
              <span className="text-small text-ink-subtle tabular">from {rating.countAtLeast}+ ratings</span>
            </p>
            <div className="w-56">
              <Bars
                // 1 to 5 stars, left to right: the last bar, 5 stars, is the one in the live colour.
                label="How many gave each number of stars"
                bars={[...rating.stars]
                  .sort((one, other) => one.stars - other.stars)
                  .map((row) => ({
                    key: String(row.stars),
                    value: row.countAtLeast,
                    label: `${row.stars}★`,
                    spoken:
                      row.countAtLeast === 0
                        ? `${row.stars} stars: fewer than 5 ratings`
                        : `${row.stars} stars: ${row.countAtLeast}+ ratings`,
                  }))}
              />
            </div>
          </div>
          <TagChips tags={rating.tags} />
          <p className="text-caption text-ink-subtle">
            The last 90 days, worked out once a day. You never see who rated or what they wrote.
          </p>
        </>
      ) : (
        <>
          <p className="text-body">No ratings yet</p>
          <p className="text-caption text-ink-subtle">Renters&apos; stars show here once 5 have rated it.</p>
        </>
      )}
    </Tile>
  );
}

function TagChips({ tags }: { tags: NonNullable<Host["rating"]>["tags"] }) {
  const shown = [
    ...tags.filter((tag) => tag.good).slice(0, GOOD_SHOWN),
    ...tags.filter((tag) => !tag.good).slice(0, PROBLEMS_SHOWN),
  ];
  if (shown.length === 0) {
    return null;
  }
  return (
    <ul aria-label="What renters said most" className="flex flex-wrap gap-2">
      {shown.map((tag) => (
        <li
          key={tag.tag}
          data-tag={tag.tag}
          data-good={tag.good}
          className="inline-flex items-center gap-2 rounded-full bg-surface-2 px-2 py-1 text-caption font-medium whitespace-nowrap text-ink"
        >
          <span
            aria-hidden="true"
            className={tag.good ? "size-1.5 rounded-full bg-success" : "size-1.5 rounded-full bg-warning"}
          />
          <span>{tagWords(tag.tag)}</span>
          <span className="text-ink-subtle tabular">{tag.countAtLeast}+</span>
        </li>
      ))}
    </ul>
  );
}
