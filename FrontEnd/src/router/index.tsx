import { lazy, Suspense, type LazyExoticComponent } from 'react';
import { createBrowserRouter, Navigate } from 'react-router-dom';
import { Result, Button } from 'antd';
import { useNavigate } from 'react-router-dom';
import BasicLayout from '@/layouts';
import componentMap from './componentMap';
import type { MenuTree } from '@/types/menu';
import { PageLoading } from '@ant-design/pro-components';
import { RouteErrorPage } from '@/components/PageErrorBoundary';
import { getRouterBasename } from '@/utils/basePath';
import { resolveMenuFullPath, toMenuRelativePath } from '@/utils/menuPath';

// eslint-disable-next-line react-refresh/only-export-components
function PagePlaceholder() {
  const navigate = useNavigate();
  return (
    <Result
      status='warning'
      title='页面开发中...'
      subTitle='该菜单对应的页面组件尚未创建，请在 src/pages/ 下添加对应路径的 index.tsx 文件'
      extra={
        <Button
          type='primary'
          onClick={() => navigate('/workbench')}
        >
          返回首页
        </Button>
      }
    />
  );
}

const Login = lazy(() => import('@/pages/login'));
const OnlineKfPage = lazy(() => import('@/pages/online-kf'));
const NotFound = lazy(() => import('@/pages/404'));
const Demo = lazy(() => import('@/pages/test/demo'));
const DataScopePage = lazy(() => import('@/pages/system/data-scope'));
const DingTalkBridgePage = lazy(() => import('@/pages/dingtalk/bridge'));
const CashierAssistantPage = lazy(() => import('@/pages/train/cashier-assistant'));
const LinkMonitorFillPage = lazy(() => import('@/pages/robot/link-monitor/fill'));
const HrReviewEntryPage = lazy(() => import('@/pages/hr/review-entry'));
const EcomLayout = lazy(() => import('@/layouts/EcomLayout'));
const EcomDataPage = lazy(() => import('@/pages/ecom/data'));
const EcomShopsPage = lazy(() => import('@/pages/ecom/shops'));
const EcomBoardPage = lazy(() => import('@/pages/ecom/board'));
const EcomAclPage = lazy(() => import('@/pages/ecom/acl'));

function withSuspense(Component: LazyExoticComponent<any>) {
  return (
    <Suspense fallback={<PageLoading />}>
      <Component />
    </Suspense>
  );
}

function isForeignAbsolutePath(menuPath: string | undefined, parentFullPath: string) {
  const clean = (menuPath || '').replace(/^\//, '');
  if (!parentFullPath || !clean.includes('/')) return false;
  return clean !== parentFullPath && !clean.startsWith(parentFullPath + '/');
}

function buildDynamicRoutes(menus: MenuTree[], parentPath = ''): any[] {
  if (!menus || !Array.isArray(menus)) return [];
  const routes: any[] = [];

  for (const menu of menus) {
    if (!menu.path) continue;

    const clean = menu.path.replace(/^\//, '');
    const fullPath = resolveMenuFullPath(menu.path, parentPath);
    const relativePath = toMenuRelativePath(fullPath, parentPath);
    const elementKey = '/' + fullPath;
    const hasComponent = !!componentMap[elementKey];
    const hasChildren = !!(menu.children && menu.children.length > 0);
    const isDir = menu.menuType === 'M' || (!hasComponent && hasChildren);
    // 自动监测合并为单页后，目录仍可能暂时带着旧子菜单，优先挂 index
    if (fullPath === 'geo/auto' && hasComponent) {
      routes.push({
        path: relativePath,
        element: withSuspense(componentMap[elementKey]),
        errorElement: <RouteErrorPage />,
      });
      if (hasChildren) {
        routes.push(...buildDynamicRoutes(menu.children, parentPath));
      }
      continue;
    }

    if (isDir && hasChildren) {
      // 叶子 path 含 / 且不属于当前父级（如 hr/board 被拖到「数据看板」下）时，
      // 侧栏仍打开 /hr/board，路由必须挂在原父级，不能嵌进新目录。
      const foreign = (menu.children || []).filter((child) => isForeignAbsolutePath(child.path, fullPath));
      const own = (menu.children || []).filter((child) => !isForeignAbsolutePath(child.path, fullPath));
      if (foreign.length) {
        routes.push(...buildDynamicRoutes(foreign, parentPath));
      }
      if (!own.length) {
        continue;
      }
      // 中间分组目录（如 geo/config）：扁平挂到当前父级，不改变叶子 URL（仍为 /geo/topic）
      // 顶层业务目录（geo / system）：保留一层 layout 路由
      const isGroupingOnly = clean.includes('/') || (!!parentPath && !clean.startsWith(parentPath));
      if (isGroupingOnly) {
        routes.push(...buildDynamicRoutes(own, parentPath));
        continue;
      }
      routes.push({
        path: relativePath,
        errorElement: <RouteErrorPage />,
        children: buildDynamicRoutes(own, fullPath),
      });
      continue;
    }

    routes.push({
      path: relativePath,
      element: hasComponent ? withSuspense(componentMap[elementKey]) : <PagePlaceholder />,
      errorElement: <RouteErrorPage />,
      children: hasChildren ? buildDynamicRoutes(menu.children, fullPath) : undefined,
    });
  }

  return routes;
}

export function createAppRouter(menus: MenuTree[], isLoggedIn: boolean) {
  const basename = getRouterBasename();
  const routerOpts = basename ? { basename } : undefined;

  if (!isLoggedIn) {
    return createBrowserRouter(
      [
        {
          path: '/login',
          element: withSuspense(Login),
          errorElement: <RouteErrorPage />,
        },
        {
          path: '/online-kf',
          element: withSuspense(OnlineKfPage),
          errorElement: <RouteErrorPage />,
        },
        {
          path: '/dingtalk/bridge',
          element: withSuspense(DingTalkBridgePage),
          errorElement: <RouteErrorPage />,
        },
        {
          path: '/train/cashier-assistant',
          element: withSuspense(CashierAssistantPage),
          errorElement: <RouteErrorPage />,
        },
        {
          path: '/robot/link-monitor/fill',
          element: withSuspense(LinkMonitorFillPage),
          errorElement: <RouteErrorPage />,
        },
        {
          path: '/hr/review-entry',
          element: withSuspense(HrReviewEntryPage),
          errorElement: <RouteErrorPage />,
        },
        {
          path: '*',
          element: (
            <Navigate
              to='/login'
              replace
            />
          ),
        },
      ],
      routerOpts,
    );
  }

  const dynamicRoutes = buildDynamicRoutes(menus);

  return createBrowserRouter(
    [
      {
        path: '/login',
        element: (
          <Navigate
            to='/'
            replace
          />
        ),
      },
      {
        path: '/online-kf',
        element: withSuspense(OnlineKfPage),
        errorElement: <RouteErrorPage />,
      },
      {
        path: '/dingtalk/bridge',
        element: withSuspense(DingTalkBridgePage),
        errorElement: <RouteErrorPage />,
      },
      {
        path: '/train/cashier-assistant',
        element: withSuspense(CashierAssistantPage),
        errorElement: <RouteErrorPage />,
      },
      {
        path: '/robot/link-monitor/fill',
        element: withSuspense(LinkMonitorFillPage),
        errorElement: <RouteErrorPage />,
      },
      {
        path: '/hr/review-entry',
        element: withSuspense(HrReviewEntryPage),
        errorElement: <RouteErrorPage />,
      },
      {
        path: '/ecom',
        element: withSuspense(EcomLayout),
        errorElement: <RouteErrorPage />,
        children: [
          {
            index: true,
            element: (
              <Navigate
                to='/ecom/data'
                replace
              />
            ),
          },
          { path: 'data', element: withSuspense(EcomDataPage), errorElement: <RouteErrorPage /> },
          { path: 'shops', element: withSuspense(EcomShopsPage), errorElement: <RouteErrorPage /> },
          { path: 'board', element: withSuspense(EcomBoardPage), errorElement: <RouteErrorPage /> },
          { path: 'acl', element: withSuspense(EcomAclPage), errorElement: <RouteErrorPage /> },
          {
            path: 'import',
            element: (
              <Navigate
                to='/ecom/data'
                replace
              />
            ),
          },
          {
            path: 'facts',
            element: (
              <Navigate
                to='/ecom/data'
                replace
              />
            ),
          },
          {
            path: 'archive',
            element: (
              <Navigate
                to='/ecom/data'
                replace
              />
            ),
          },
          {
            path: 'targets',
            element: (
              <Navigate
                to='/ecom/board'
                replace
              />
            ),
          },
        ],
      },
      {
        path: '/',
        element: <BasicLayout />,
        children: [
          {
            index: true,
            element: (
              <Navigate
                to='/workbench'
                replace
              />
            ),
          },
          {
            path: '/demo',
            element: withSuspense(Demo),
            errorElement: <RouteErrorPage />,
          },
          {
            path: '/system/data-scope',
            element: withSuspense(DataScopePage),
            errorElement: <RouteErrorPage />,
          },
          ...dynamicRoutes,
          { path: '*', element: <NotFound />, errorElement: <RouteErrorPage /> },
        ],
      },
    ],
    routerOpts,
  );
}
