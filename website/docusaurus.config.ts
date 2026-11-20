import {themes as prismThemes} from 'prism-react-renderer';
import type {Config} from '@docusaurus/types';
import type * as Preset from '@docusaurus/preset-classic';

const config: Config = {
  title: 'Votee',
  tagline: 'Study guide cho một voting engine: correctness dưới concurrency, saga, outbox, projection',
  favicon: 'img/favicon.svg',

  future: {
    v4: true,
  },

  url: 'http://localhost',
  baseUrl: '/',

  onBrokenLinks: 'throw',
  onBrokenAnchors: 'throw',

  i18n: {
    defaultLocale: 'vi',
    locales: ['vi'],
  },

  markdown: {
    // Plain .md files are parsed as CommonMark (the English reference docs contain
    // characters such as `<=` that MDX would reject); .mdx files keep JSX support.
    format: 'detect',
    mermaid: true,
    hooks: {
      onBrokenMarkdownLinks: 'throw',
    },
  },

  themes: [
    '@docusaurus/theme-mermaid',
    [
      '@easyops-cn/docusaurus-search-local',
      {
        hashed: true,
        language: ['en', 'vi'],
        docsRouteBasePath: ['/docs', '/reference'],
        docsPluginIdForPreferredVersion: undefined,
        indexBlog: false,
        highlightSearchTermsOnTargetPage: true,
        explicitSearchResultPath: true,
      },
    ],
  ],

  presets: [
    [
      'classic',
      {
        docs: {
          sidebarPath: './sidebars.ts',
          exclude: ['**/_*.{md,mdx}'],
          showLastUpdateTime: false,
        },
        blog: false,
        theme: {
          customCss: './src/css/custom.css',
        },
      } satisfies Preset.Options,
    ],
  ],

  plugins: [
    [
      '@docusaurus/plugin-content-docs',
      {
        id: 'reference',
        path: '../docs',
        routeBasePath: 'reference',
        sidebarPath: './sidebars.reference.ts',
        // Keep "0001-" in ADR routes so URLs match the file names.
        numberPrefixParser: false,
      },
    ],
  ],

  themeConfig: {
    image: 'img/logo.svg',
    colorMode: {
      defaultMode: 'light',
      respectPrefersColorScheme: true,
    },
    docs: {
      sidebar: {
        hideable: true,
        autoCollapseCategories: false,
      },
    },
    tableOfContents: {
      minHeadingLevel: 2,
      maxHeadingLevel: 3,
    },
    navbar: {
      title: 'Votee',
      logo: {
        alt: 'Votee',
        src: 'img/logo.svg',
      },
      hideOnScroll: false,
      items: [
        {type: 'docSidebar', sidebarId: 'study', position: 'left', label: 'Study guide'},
        {
          type: 'dropdown',
          label: 'Services',
          position: 'left',
          items: [
            {to: '/docs/voting-service/overview', label: 'Voting Service (Go)'},
            {to: '/docs/campaign-service/overview', label: 'Campaign Service'},
            {to: '/docs/credit-service/overview', label: 'Credit Service'},
            {to: '/docs/platform-common/overview', label: 'Platform Common'},
          ],
        },
        {to: '/docs/database/schemas', label: 'Database', position: 'left'},
        {to: '/docs/testing/strategy', label: 'Testing', position: 'left'},
        {
          type: 'docSidebar',
          sidebarId: 'reference',
          docsPluginId: 'reference',
          position: 'right',
          label: 'Reference (EN)',
        },
      ],
    },
    footer: {
      style: 'dark',
      links: [
        {
          title: 'Bắt đầu',
          items: [
            {label: 'Tổng quan', to: '/docs/getting-started/overview'},
            {label: 'Cách đọc & lộ trình học', to: '/docs/getting-started/how-to-read'},
            {label: 'Quickstart', to: '/docs/getting-started/quickstart'},
          ],
        },
        {
          title: 'Services',
          items: [
            {label: 'Voting Service (Go)', to: '/docs/voting-service/overview'},
            {label: 'Campaign Service', to: '/docs/campaign-service/overview'},
            {label: 'Credit Service', to: '/docs/credit-service/overview'},
            {label: 'Platform Common', to: '/docs/platform-common/overview'},
          ],
        },
        {
          title: 'Ôn tập',
          items: [
            {label: 'Glossary', to: '/docs/review/glossary'},
            {label: 'Câu hỏi ôn tập', to: '/docs/review/questions'},
            {label: 'Code review checklist', to: '/docs/review/code-review-checklist'},
            {label: 'ADRs (EN)', to: '/reference/adr/'},
          ],
        },
      ],
      copyright: `Votee study docs · built with Docusaurus`,
    },
    prism: {
      theme: prismThemes.github,
      darkTheme: prismThemes.dracula,
      additionalLanguages: ['java', 'sql', 'bash', 'json', 'yaml', 'lua', 'go', 'makefile'],
    },
    mermaid: {
      theme: {light: 'neutral', dark: 'dark'},
    },
  } satisfies Preset.ThemeConfig,
};

export default config;
