import type {LoadContext, Plugin} from '@docusaurus/types';
import type {BlogContent} from '@docusaurus/plugin-content-blog';

/** One part of the devblog series, as shown in the blog sidebar. */
export type BlogSeriesPart = {
  /** Part number taken from the `phan-N` tag. */
  number: number;
  /** The `phan-N` tag label from blog/tags.yml, e.g. "Phần 2 · Nền tảng engineering". */
  label: string;
};

/** Global data exposed to the client: the series part of each blog post, keyed by permalink. */
export type BlogSeriesPartsData = {
  partByPermalink: Record<string, BlogSeriesPart>;
};

// Part tags are declared in blog/tags.yml as `phan-N` with permalink `/phan-N-<name>`.
const PART_TAG_PERMALINK = /\/tags\/phan-(\d+)(?:-|$)/;

/**
 * Exposes which series part each blog post belongs to, so the blog sidebar can group
 * posts by part instead of by year. The part comes from the post's `phan-N` tag.
 */
export default function blogSeriesPartsPlugin(_context: LoadContext): Plugin {
  return {
    name: 'blog-series-parts',
    async allContentLoaded({allContent, actions}) {
      const blog = allContent['docusaurus-plugin-content-blog']?.default as BlogContent | undefined;
      const partByPermalink: Record<string, BlogSeriesPart> = {};
      for (const post of blog?.blogPosts ?? []) {
        for (const tag of post.metadata.tags) {
          const match = PART_TAG_PERMALINK.exec(tag.permalink);
          if (match) {
            partByPermalink[post.metadata.permalink] = {number: Number(match[1]), label: tag.label};
            break;
          }
        }
      }
      actions.setGlobalData({partByPermalink} satisfies BlogSeriesPartsData);
    },
  };
}
