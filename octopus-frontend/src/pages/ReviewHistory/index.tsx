import { Navigate, useLocation } from 'react-router-dom';

/** Keep existing bookmarks while using one result management surface. */
export default function ReviewHistoryPage() {
  const { search } = useLocation();
  return <Navigate to={`/review${search}`} replace />;
}
