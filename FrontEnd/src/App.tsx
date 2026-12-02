import { useEffect, useMemo, useRef } from 'react';
import { RouterProvider } from 'react-router-dom';
import { useSelector, useDispatch } from 'react-redux';
import { Spin, App as AntdApp, ConfigProvider } from 'antd';
import zhCN from 'antd/locale/zh_CN';
import dayjs from 'dayjs';
import 'dayjs/locale/zh-cn';
import { createAppRouter } from '@/router';
import { getInfo } from '@/store/slices/userSlice';
import { StaticFunctionCapture } from '@/store/slices/staticFunctionSlice';
import { checkSessionApi } from '@/api/auth';
import type { RootState, AppDispatch } from '@/store';

dayjs.locale('zh-cn');

export default function App() {
  const dispatch = useDispatch<AppDispatch>();
  const themeConfig = useSelector((state: RootState) => state.theme.config);
  const token = useSelector((state: RootState) => state.user.token);
  const menus = useSelector((state: RootState) => state.menu.menus);
  const routesLoaded = useSelector((state: RootState) => state.menu.routesLoaded);

  const fetchingRef = useRef(false);
  // 催评落地页自己做免登；七鱼侧边栏只展示地址，两者都不能等后台会话，也不能被互踢跳走
  const pathname = window.location.pathname || '';
  const onStandalonePage = pathname.includes('/hr/review-entry') || pathname.includes('/online-kf');

  useEffect(() => {
    if (onStandalonePage) {
      return;
    }
    if (token && !routesLoaded && !fetchingRef.current) {
      fetchingRef.current = true;
      dispatch(getInfo()).finally(() => {
        fetchingRef.current = false;
      });
    }
  }, [token, routesLoaded, dispatch, onStandalonePage]);

  // 定时探活：被其他设备强制下线后尽快跳回登录页。独立落地页不参与互踢，这里不探活。
  useEffect(() => {
    if (!token || onStandalonePage) {
      return;
    }
    const timer = window.setInterval(() => {
      checkSessionApi().catch(() => {
        // 4011 / 401 由 request 拦截器处理跳转
      });
    }, 10000);
    return () => window.clearInterval(timer);
  }, [token, onStandalonePage]);

  const isLoggedIn = !!token && routesLoaded && !onStandalonePage;
  const showLoading = !!token && !routesLoaded && !onStandalonePage;
  // 登录态变化才重建路由；避免每次渲染 new createBrowserRouter 导致导航丢状态
  const router = useMemo(() => createAppRouter(menus, isLoggedIn), [menus, isLoggedIn]);

  return (
    <ConfigProvider
      locale={zhCN}
      theme={themeConfig}
    >
      <AntdApp message={{ maxCount: 1 }}>
        <StaticFunctionCapture />
        {showLoading ? (
          <div className='flex min-h-screen items-center justify-center'>
            <Spin size='large' />
          </div>
        ) : (
          <RouterProvider
            key={isLoggedIn ? 'in' : 'out'}
            router={router}
          />
        )}
      </AntdApp>
    </ConfigProvider>
  );
}
