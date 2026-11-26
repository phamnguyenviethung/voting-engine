import {createContext, useContext, type ComponentProps, type ReactNode} from 'react';
import MDXComponents from '@theme-original/MDXComponents';
import {LightboxFrame} from '../components/MediaLightbox/LightboxFrame';

const InsideLinkContext = createContext(false);

const OriginalA = MDXComponents.a;
const OriginalImg = MDXComponents.img;

function Anchor(props: ComponentProps<'a'>): ReactNode {
  return (
    <InsideLinkContext.Provider value={true}>
      <OriginalA {...props} />
    </InsideLinkContext.Provider>
  );
}

function Image(props: ComponentProps<'img'>): ReactNode {
  const insideLink = useContext(InsideLinkContext);
  if (insideLink) {
    return <OriginalImg {...props} />;
  }
  return (
    <LightboxFrame kind="image" label="Phóng to hình ảnh">
      <OriginalImg {...props} />
    </LightboxFrame>
  );
}

// Wide tables scroll inside their own container instead of stretching the page on narrow screens.
function Table(props: ComponentProps<'table'>): ReactNode {
  return (
    <div className="table-scroll">
      <table {...props} />
    </div>
  );
}

export default {
  ...MDXComponents,
  a: Anchor,
  img: Image,
  table: Table,
};
