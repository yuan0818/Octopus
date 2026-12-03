import { Navigate, useLocation } from 'react-router-dom';
import { backgroundAnalysisPath } from '../BusinessTesting/navigationModel';

export default function BackgroundAnalysisPage() {
  const { search } = useLocation();
  return <Navigate replace to={backgroundAnalysisPath(search)} />;
}
