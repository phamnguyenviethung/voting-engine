import type {ReactNode} from 'react';
import type {Props} from '@theme/Root';
import {LightboxProvider} from '../components/MediaLightbox/MediaLightboxContext';
import {MediaLightbox} from '../components/MediaLightbox/MediaLightbox';

export default function Root({children}: Props): ReactNode {
  return (
    <LightboxProvider>
      {children}
      <MediaLightbox />
    </LightboxProvider>
  );
}
