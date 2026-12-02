import type {SidebarsConfig} from '@docusaurus/plugin-content-docs';

// The sidebar reads from overview to detail: introduction, business, solution architecture,
// per-service detail (in business-flow order), database, testing, operations, reference.
// Page order is declared here rather than through sidebar_position.
const sidebars: SidebarsConfig = {
  study: [
    {
      type: 'category',
      collapsible: false,
      collapsed: false,
      label: 'Giới thiệu',
      items: ['getting-started/overview', 'getting-started/how-to-read', 'getting-started/quickstart'],
    },
    {
      type: 'category',
      collapsible: false,
      collapsed: false,
      label: 'Nghiệp vụ',
      link: {
        type: 'generated-index',
        slug: '/business',
        description: 'Các case cần giải, phạm vi, các bên liên quan và quy tắc nghiệp vụ của hệ thống.',
      },
      items: [
        'business/scope-and-actors',
        {
          type: 'category',
          label: 'Bài toán & các case',
          link: {type: 'doc', id: 'business/cases'},
          items: [
            'business/voting',
            'business/campaign',
            'business/identity',
            'business/payment',
            'business/credit',
            'business/results',
          ],
        },
        'business/rules',
      ],
    },
    {
      type: 'category',
      collapsible: false,
      collapsed: false,
      label: 'Kiến trúc giải pháp',
      link: {
        type: 'generated-index',
        slug: '/architecture',
        description: 'Bức tranh tổng thể: overview, ownership, consistency, event và các luồng end-to-end.',
      },
      items: [
        'architecture/overview',
        {
          type: 'category',
          label: 'Domain & Data',
          link: {type: 'doc', id: 'architecture/bounded-contexts'},
          items: [
            'architecture/bounded-contexts/database-isolation',
            'architecture/bounded-contexts/storage-roles',
            'architecture/bounded-contexts/shared-code-boundary',
          ],
        },
        {
          type: 'category',
          label: 'Consistency & Concurrency',
          link: {type: 'doc', id: 'architecture/consistency'},
          items: [
            'architecture/consistency/read-committed-concurrency',
            'architecture/consistency/time-and-closing-barrier',
          ],
        },
        {
          type: 'category',
          label: 'Communication & Events',
          link: {type: 'doc', id: 'architecture/communication'},
          items: [
            'architecture/communication/sync-resilience',
            'architecture/communication/outbox-and-async',
            'architecture/event-catalog',
            'architecture/event-catalog/partitioning-and-ordering',
            'architecture/event-catalog/idempotency-and-dlq',
          ],
        },
        {
          type: 'category',
          label: 'End-to-End Flows',
          link: {type: 'doc', id: 'architecture/flows'},
          items: [
            'architecture/flows/free-vote',
            'architecture/flows/paid-vote',
            'architecture/flows/credit-purchase',
            'architecture/flows/campaign-sync',
            'architecture/flows/finalization',
            'architecture/flows/correction',
          ],
        },
        {
          type: 'category',
          label: 'Edge & Deployment',
          link: {
            type: 'generated-index',
            slug: '/architecture/edge-and-deployment',
            description: 'API Gateway, Edge Defense, Network Isolation và triển khai Docker Compose.',
          },
          items: [
            'architecture/api-gateway',
            'architecture/api-gateway/edge-defense-and-isolation',
            'architecture/deployment',
            'architecture/deployment/startup-and-packaging',
          ],
        },
        'architecture/code-structure',
      ],
    },
    {
      type: 'category',
      collapsible: false,
      collapsed: false,
      label: 'Services',
      link: {
        type: 'generated-index',
        slug: '/services',
        description: 'Thiết kế và code của từng service, theo thứ tự của luồng nghiệp vụ.',
      },
      items: [
        {type: 'doc', id: 'identity-service/overview', label: 'Identity'},
        {
          type: 'category',
          label: 'Campaign',
          link: {type: 'doc', id: 'campaign-service/overview'},
          items: [
            'campaign-service/lifecycle',
            'campaign-service/scheduler-snapshot',
            'campaign-service/finalization-handshake',
          ],
        },
        {
          type: 'category',
          label: 'Voting',
          link: {type: 'doc', id: 'voting-service/overview'},
          items: [
            'voting-service/vote-acceptance',
            'voting-service/idempotency',
            'voting-service/quota',
            'voting-service/campaign-snapshot',
            'voting-service/paid-vote-saga',
            'voting-service/outbox',
            'voting-service/ranking',
            'voting-service/finalization',
            'voting-service/integrity-review',
            'voting-service/campaign-integrity-rules',
            'voting-service/http-api',
            'voting-service/platform',
          ],
        },
        {type: 'doc', id: 'payment-service/overview', label: 'Payment'},
        {
          type: 'category',
          label: 'Credit',
          link: {type: 'doc', id: 'credit-service/overview'},
          items: ['credit-service/accounts-ledger-reservations', 'credit-service/saga-participant'],
        },
        {
          type: 'category',
          label: 'Platform Common',
          link: {type: 'doc', id: 'platform-common/overview'},
          items: [
            'platform-common/outbox',
            'platform-common/events',
            'platform-common/kafka-errors',
            'platform-common/api-errors',
          ],
        },
      ],
    },
    {
      type: 'category',
      collapsible: false,
      collapsed: false,
      label: 'Cơ sở dữ liệu',
      link: {
        type: 'generated-index',
        slug: '/database',
        description: 'Schema, migration và các pattern concurrency của PostgreSQL dùng trong Votee.',
      },
      items: [
        'database/schemas',
        'database/principles',
        {
          type: 'category',
          label: 'Schemas',
          items: [
            'database/schemas/voting',
            'database/schemas/ranking',
            'database/schemas/campaign',
            'database/schemas/credit',
            'database/schemas/identity',
            'database/schemas/payment',
            'database/schemas/integrity',
          ],
        },
        'database/concurrency-patterns',
        'database/migrations',
      ],
    },
    {
      type: 'category',
      collapsible: false,
      collapsed: false,
      label: 'Kiểm thử',
      link: {
        type: 'generated-index',
        slug: '/testing',
        description: 'Chiến lược kiểm thử, fixture và những gì mỗi suite chứng minh.',
      },
      items: ['testing/strategy', 'testing/fixtures', 'testing/suites'],
    },
    {
      type: 'category',
      collapsible: false,
      collapsed: false,
      label: 'Hạ tầng',
      link: {
        type: 'generated-index',
        slug: '/infra',
        description: 'Năm PostgreSQL instance độc lập, Kafka KRaft, Redis, đóng gói Docker, CI pipeline và triển khai trên AWS (EKS, RDS, MSK, CloudFront).',
      },
      items: [
        'infra/overview',
        'infra/databases-and-messaging',
        'infra/docker-and-ci',
        'infra/aws-overview',
        'infra/aws-foundation-and-data',
        'infra/kubernetes-eks',
        'infra/aws-edge-and-operations',
        'infra/localstack',
      ],
    },
    {
      type: 'category',
      collapsible: false,
      collapsed: false,
      label: 'Vận hành',
      link: {
        type: 'generated-index',
        slug: '/operations',
        description: 'Process, runbook, metrics, kết quả load và chaos.',
      },
      items: ['operations/runbook', 'operations/observability', 'operations/performance'],
    },
    {
      type: 'category',
      collapsible: false,
      collapsed: false,
      label: 'Tham chiếu',
      link: {
        type: 'generated-index',
        slug: '/review',
        description: 'Glossary, câu hỏi thường gặp và checklist review code.',
      },
      items: ['review/glossary', 'review/faq', 'review/code-review-checklist'],
    },
  ],
};

export default sidebars;
