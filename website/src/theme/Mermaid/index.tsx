import type {ReactNode} from 'react';
import OriginalMermaid from '@theme-original/Mermaid';
import type {Props} from '@theme/Mermaid';
import {LightboxFrame} from '../../components/MediaLightbox/LightboxFrame';

export default function MermaidWrapper(props: Props): ReactNode {
  return (
    <LightboxFrame kind="mermaid" label="Phóng to sơ đồ">
      <OriginalMermaid {...props} />
    </LightboxFrame>
  );
}
