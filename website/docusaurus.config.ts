import {themes as prismThemes} from 'prism-react-renderer';
import type {Config} from '@docusaurus/types';
import type * as Preset from '@docusaurus/preset-classic';
import {FONT_OPTIONS, FONT_STORAGE_KEY} from './src/fonts';
import blogSeriesPartsPlugin from './plugins/blog-series-parts';

const config: Config = {
  title: 'Votee',
  tagline: 'Tài liệu kỹ thuật của hệ thống bình chọn Votee: nghiệp vụ, kiến trúc, thiết kế service, dữ liệu và kiểm thử',
  favicon: 'img/favicon.svg',

  future: {
    v4: true,
  },

  // VERCEL_PROJECT_PRODUCTION_URL is set by Vercel at build time (no protocol); local builds keep localhost.
  url: process.env.VERCEL_PROJECT_PRODUCTION_URL
    ? `https://${process.env.VERCEL_PROJECT_PRODUCTION_URL}`
    : 'http://localhost',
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

  // Applies the saved reading font before first paint to avoid a flash of the default font.
  headTags: [
    {
      tagName: 'script',
      attributes: {},
      innerHTML: `(function(){try{var f=localStorage.getItem(${JSON.stringify(FONT_STORAGE_KEY)});if(f&&${JSON.stringify(
        FONT_OPTIONS.map((font) => font.id),
      )}.indexOf(f)>-1){document.documentElement.setAttribute('data-font',f);}}catch(e){}})();`,
    },
  ],

  themes: [
    '@docusaurus/theme-mermaid',
    [
      '@easyops-cn/docusaurus-search-local',
      {
        hashed: true,
        language: ['en', 'vi'],
        docsRouteBasePath: ['/docs', '/reference'],
        docsPluginIdForPreferredVersion: undefined,
        indexBlog: true,
        blogRouteBasePath: ['/blog'],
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
        blog: {
          path: 'blog',
          routeBasePath: 'blog',
          blogTitle: 'Devblog',
          blogDescription: 'Series "Votee từ bên trong": dẫn dắt từ bài toán nghiệp vụ tới từng quyết định kiến trúc của hệ thống bình chọn Votee.',
          blogSidebarTitle: 'Series Votee từ bên trong',
          blogSidebarCount: 'ALL',
          // Posts form one ordered series, so the list reads from the first post onward.
          sortPosts: 'ascending',
          showReadingTime: true,
          exclude: ['**/_*.{md,mdx}'],
          authorsMapPath: 'authors.yml',
          tags: 'tags.yml',
          onInlineTags: 'throw',
          onInlineAuthors: 'throw',
          onUntruncatedBlogPosts: 'throw',
        },
        theme: {
          customCss: './src/css/custom.css',
        },
      } satisfies Preset.Options,
    ],
  ],

  plugins: [
    blogSeriesPartsPlugin,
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
        {type: 'docSidebar', sidebarId: 'study', position: 'left', label: 'Tài liệu'},
        {to: '/blog', label: 'Devblog', position: 'left'},
        {to: '/docs/business/scope-and-actors', label: 'Nghiệp vụ', position: 'left'},
        {to: '/docs/architecture/overview', label: 'Kiến trúc', position: 'left'},
        {
          type: 'dropdown',
          label: 'Services',
          position: 'left',
          items: [
            {to: '/docs/identity-service/overview', label: 'Identity'},
            {to: '/docs/campaign-service/overview', label: 'Campaign'},
            {to: '/docs/voting-service/overview', label: 'Voting'},
            {to: '/docs/payment-service/overview', label: 'Payment'},
            {to: '/docs/credit-service/overview', label: 'Credit'},
            {to: '/docs/platform-common/overview', label: 'Platform Common'},
          ],
        },
        {to: '/docs/database/schemas', label: 'Database', position: 'left'},
        {to: '/docs/testing/strategy', label: 'Kiểm thử', position: 'left'},
        {
          type: 'docSidebar',
          sidebarId: 'reference',
          docsPluginId: 'reference',
          position: 'right',
          label: 'Reference (EN)',
        },
        {type: 'custom-fontPicker', position: 'right'},
      ],
    },
    footer: {
      style: 'light',
      links: [
        {
          title: 'Giới thiệu',
          items: [
            {label: 'Tổng quan', to: '/docs/getting-started/overview'},
            {label: 'Hướng dẫn đọc tài liệu', to: '/docs/getting-started/how-to-read'},
            {label: 'Quickstart', to: '/docs/getting-started/quickstart'},
            {label: 'Devblog: Votee từ bên trong', to: '/blog'},
          ],
        },
        {
          title: 'Nghiệp vụ & kiến trúc',
          items: [
            {label: 'Phạm vi & các bên liên quan', to: '/docs/business/scope-and-actors'},
            {label: 'Quy tắc nghiệp vụ', to: '/docs/business/rules'},
            {label: 'Architecture overview', to: '/docs/architecture/overview'},
            {label: 'End-to-end flows', to: '/docs/architecture/flows'},
          ],
        },
        {
          title: 'Tham chiếu',
          items: [
            {label: 'Glossary', to: '/docs/review/glossary'},
            {label: 'Code review checklist', to: '/docs/review/code-review-checklist'},
          ],
        },
      ],
      copyright: `Votee technical documentation · built with Docusaurus`,
    },
    prism: {
      theme: prismThemes.github,
      darkTheme: prismThemes.vsDark,
      additionalLanguages: ['java', 'sql', 'bash', 'json', 'yaml', 'lua', 'go', 'makefile'],
    },
    mermaid: {
      theme: {light: 'base', dark: 'base'},
      options: {
        themeVariables: {
          background: '#ffffff',
          primaryColor: '#ffffff',
          primaryTextColor: '#000000',
          primaryBorderColor: '#000000',
          lineColor: '#000000',
          secondaryColor: '#ffffff',
          tertiaryColor: '#ffffff',
          noteBkgColor: '#ffffff',
          noteTextColor: '#000000',
          noteBorderColor: '#000000',
          clusterBkg: '#ffffff',
          clusterBorder: '#000000',
          edgeLabelBackground: '#ffffff',
          actorBkg: '#ffffff',
          actorBorder: '#000000',
          actorTextColor: '#000000',
          signalColor: '#000000',
          signalTextColor: '#000000',
        },
      },
    },
  } satisfies Preset.ThemeConfig,
};

export default config;
