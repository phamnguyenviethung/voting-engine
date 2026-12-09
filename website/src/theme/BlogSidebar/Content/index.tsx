import {memo, type ReactNode} from 'react';
import {usePluginData} from '@docusaurus/useGlobalData';
import Heading from '@theme/Heading';
import type {Props} from '@theme/BlogSidebar/Content';
import type {BlogSidebarItem} from '@docusaurus/plugin-content-blog';
import type {BlogSeriesPartsData} from '../../../../plugins/blog-series-parts';
import styles from './styles.module.css';

type PartGroup = {key: string; label: string | null; items: BlogSidebarItem[]};

// Groups consecutive posts by series part, keeping the sidebar's (ascending) post order.
// Posts without a part tag are grouped under no heading.
function groupByPart(items: BlogSidebarItem[], data: BlogSeriesPartsData): PartGroup[] {
  const groups: PartGroup[] = [];
  for (const item of items) {
    const part = data.partByPermalink[item.permalink];
    const key = part ? `part-${part.number}` : 'other';
    const last = groups[groups.length - 1];
    if (last?.key === key) {
      last.items.push(item);
    } else {
      groups.push({key, label: part?.label ?? null, items: [item]});
    }
  }
  return groups;
}

function BlogSidebarContent({items, ListComponent}: Props): ReactNode {
  const data = usePluginData('blog-series-parts') as BlogSeriesPartsData;
  return (
    <>
      {groupByPart(items, data).map((group, index) => (
        <div key={`${group.key}-${index}`} role="group" className={styles.partGroup}>
          {group.label && (
            <Heading as="h3" className={styles.partHeading}>
              {group.label}
            </Heading>
          )}
          <ListComponent items={group.items} />
        </div>
      ))}
    </>
  );
}

export default memo(BlogSidebarContent);
