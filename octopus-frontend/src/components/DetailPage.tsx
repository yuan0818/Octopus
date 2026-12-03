import { useLayoutEffect, useState } from 'react';
import { createPortal } from 'react-dom';
import { Button, type DrawerProps } from 'antd';
import { ArrowLeftOutlined } from '@ant-design/icons';
import './detail-page.css';

/** Full content page for editors/details. Keeps the previous screen mounted to preserve drafts. */
export default function DetailPage({ open = true, title, children, onClose, closable = true, extra, footer, className }: DrawerProps) {
  const [host, setHost] = useState<HTMLElement | null>(null);
  useLayoutEffect(() => {
    if (!open) return;
    const root = document.querySelector<HTMLElement>('[data-detail-page-root]');
    if (!root) return;
    const element = document.createElement('div');
    element.className = 'detail-page-host';
    const scroll = root.scrollTop;
    root.appendChild(element);
    root.classList.add('has-detail-page');
    root.scrollTop = 0;
    setHost(element);
    return () => {
      element.remove();
      if (!root.querySelector(':scope > .detail-page-host')) root.classList.remove('has-detail-page');
      root.scrollTop = scroll;
      setHost(null);
    };
  }, [open]);
  if (!open || !host) return null;
  return createPortal(<section className={`detail-page ${className || ''}`}>
    <header className="detail-page-heading">
      <Button icon={<ArrowLeftOutlined />} disabled={closable === false} onClick={onClose}>返回</Button>
      <h1>{title}</h1><div className="detail-page-extra">{extra}</div>
    </header>
    <div className="detail-page-body">{children}</div>
    {footer && <footer className="detail-page-footer">{footer}</footer>}
  </section>, host);
}
