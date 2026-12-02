import { useEffect, useState } from 'react';
import { App, Form, Input, Modal } from 'antd';
import { bindLexiangUserApi } from '@/api/lexiang';
import type { UserVO } from '@/types/user';

export default function BindLexiangModal({
  user,
  open,
  onOpenChange,
  onSuccess,
}: {
  user: UserVO | null;
  open: boolean;
  onOpenChange: (open: boolean) => void;
  onSuccess: () => void;
}) {
  const { message } = App.useApp();
  const [staffId, setStaffId] = useState('');
  const [saving, setSaving] = useState(false);

  useEffect(() => {
    if (!open || !user) return;
    setStaffId(user.lexiangStaffId || '');
  }, [open, user]);

  return (
    <Modal
      title='绑定乐享'
      open={open}
      confirmLoading={saving}
      okText='保存'
      onCancel={() => onOpenChange(false)}
      onOk={() => {
        if (!user) return;
        const account = staffId.trim();
        if (!account) {
          message.warning('请填写乐享员工帐号');
          return;
        }
        setSaving(true);
        bindLexiangUserApi({ userId: user.userId, staffId: account })
          .then(() => {
            message.success('已绑定，并按乐享通讯录核对了这个员工帐号');
            onOpenChange(false);
            onSuccess();
          })
          .finally(() => setSaving(false));
      }}
    >
      <p className='mb-3 text-sm text-neutral-500'>
        填写这个用户在乐享里的员工帐号。之后他在本系统读取知识时，乐享按这个帐号自己的权限返回内容。
      </p>
      <Form layout='vertical'>
        <Form.Item label='系统用户'>
          <Input
            value={user ? user.nickname || user.username : ''}
            disabled
          />
        </Form.Item>
        <Form.Item
          label='乐享员工帐号'
          required
        >
          <Input
            value={staffId}
            placeholder='乐享成员帐号'
            onChange={(event) => setStaffId(event.target.value)}
          />
        </Form.Item>
      </Form>
    </Modal>
  );
}
