import React, { createContext, useContext, useEffect, useRef, useState } from 'react';
import { createPortal } from 'react-dom';
import { useDialog } from '../hooks/useKeyboard';
import { useLiveObject } from '../hooks/useLiveObject';
import DetailPanel from './DetailPanel';
import OrderHistory from './OrderHistory';
import OrderExecutions from './OrderExecutions';
import Icon from './icons/Icon';
import { DomainObjectType } from '../types/types';
import './DetailModal.scss';

interface DetailModalProps {
  data: any;
  /** The whole title, e.g. "Order details" (SPEC-0058). */
  title: string;
  /** Whose metamodel labels the badges show. */
  domainObject?: DomainObjectType;
  onClose: () => void;
}

type View = 'details' | 'history' | 'executions';

/**
 * The element an open DetailModal's overlay sits in (SPEC-0127). A DetailModal opened inside another
 * (an execution's details from an order's Executions tab) renders its overlay there, next to its
 * parent's, not inside the parent dialog: no transform, filter or contain on the parent can then
 * trap its fixed overlay. The element is inside the same view, so a hidden view still hides both.
 */
const DialogLayerContext = createContext<HTMLElement | null>(null);

const DetailModal: React.FC<DetailModalProps> = ({ data: opened, title, domainObject, onClose }) => {
  // The object as the stream last reported it (SPEC-0128): the dialog shows streamed updates live.
  const data = useLiveObject(domainObject, opened);
  const dialogRef = useDialog<HTMLDivElement>(onClose);
  const parentLayer = useContext(DialogLayerContext);
  const overlayRef = useRef<HTMLDivElement>(null);
  const [layer, setLayer] = useState<HTMLElement | null>(null);
  useEffect(() => {
    setLayer(overlayRef.current?.parentElement ?? null);
  }, []);
  // An order also has its command and event history (SPEC-0074) and its executions (SPEC-0125),
  // each fetched when first shown and kept while the modal is open.
  const isOrder = domainObject === 'Order' && !!data?.orderId;
  const [view, setView] = useState<View>('details');
  const [historyShown, setHistoryShown] = useState(false);
  const [executionsShown, setExecutionsShown] = useState(false);

  const select = (next: View) => {
    setView(next);
    if (next === 'history') setHistoryShown(true);
    if (next === 'executions') setExecutionsShown(true);
  };

  const tab = (id: View, label: string) => (
    <button
      type="button"
      role="tab"
      id={`detail-tab-${id}`}
      aria-selected={view === id}
      aria-controls={`detail-panel-${id}`}
      className={`detail-tab${view === id ? ' active' : ''}`}
      onClick={() => select(id)}
    >
      {label}
    </button>
  );

  const overlay = (
    <div className="modal-overlay" ref={overlayRef} onClick={onClose}>
      <div className="detail-modal" ref={dialogRef} role="dialog" aria-modal="true" aria-label={title} onClick={(e) => e.stopPropagation()}>
        <div className="modal-header">
          <h2>{title}</h2>
          <button className="close-button" onClick={onClose} aria-label="Close details">
            <Icon name="close" size={18} />
          </button>
        </div>

        {isOrder && (
          <div className="detail-tabs" role="tablist" aria-label="Order views">
            {tab('details', 'Details')}
            {tab('executions', 'Executions')}
            {tab('history', 'History')}
          </div>
        )}

        <div className="modal-content">
          {isOrder ? (
            <>
              <div role="tabpanel" id="detail-panel-details" aria-labelledby="detail-tab-details" hidden={view !== 'details'}>
                <DetailPanel data={data} domainObject={domainObject} />
              </div>
              <div role="tabpanel" id="detail-panel-executions" aria-labelledby="detail-tab-executions" hidden={view !== 'executions'}>
                {executionsShown && <OrderExecutions order={data} />}
              </div>
              <div role="tabpanel" id="detail-panel-history" aria-labelledby="detail-tab-history" hidden={view !== 'history'}>
                {historyShown && <OrderHistory orderId={data.orderId} />}
              </div>
            </>
          ) : (
            <DetailPanel data={data} domainObject={domainObject} />
          )}
        </div>

        <div className="modal-actions">
          <button onClick={onClose} className="primary-button">Close</button>
        </div>
      </div>
    </div>
  );

  const content = <DialogLayerContext.Provider value={layer}>{overlay}</DialogLayerContext.Provider>;
  return parentLayer ? createPortal(content, parentLayer) : content;
};

export default DetailModal;
