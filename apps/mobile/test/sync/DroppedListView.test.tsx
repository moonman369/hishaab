import { describe, expect, it, jest } from '@jest/globals';
import { fireEvent, render, screen, waitFor } from '@testing-library/react-native';
import { DroppedListView } from '../../src/features/sync/DroppedListView';
import { NOW, dropped } from './fixtures';

describe('Dropped list + "Upload this one anyway" (R-M021-7, R-M023-3, Q-M6)', () => {
  it('shows sender, reason and the masked sample; never a full body', async () => {
    await render(<DroppedListView items={[dropped()]} confirm={async () => false} onUploadAnyway={async () => ({ duplicate: false })} />);
    expect(screen.getByText('AX-AXISBK-S')).toBeTruthy();
    expect(screen.getByText('OTP')).toBeTruthy();
    expect(screen.getByText('48•••• is your OTP for login. Do not share.')).toBeTruthy();
  });

  it('asks first, with the "stored forever" warning; cancelling uploads nothing', async () => {
    const confirm = jest.fn(async (_t: string, _m: string) => false);
    const upload = jest.fn(async (_id: string) => ({ duplicate: false }));
    await render(<DroppedListView items={[dropped()]} confirm={confirm} onUploadAnyway={upload} />);
    await fireEvent.press(screen.getByRole('button', { name: 'Upload this one anyway' }));
    await waitFor(() => expect(confirm).toHaveBeenCalled());
    expect(confirm.mock.calls[0]?.[1]).toContain('stored forever');
    expect(upload).not.toHaveBeenCalled();
  });

  it('uploads after you confirm and says so', async () => {
    const upload = jest.fn(async (_id: string) => ({ duplicate: false }));
    await render(<DroppedListView items={[dropped()]} confirm={async () => true} onUploadAnyway={upload} />);
    await fireEvent.press(screen.getByRole('button', { name: 'Upload this one anyway' }));
    await waitFor(() => expect(upload).toHaveBeenCalledWith('a'.repeat(64)));
    expect(await screen.findByText('Uploaded.')).toBeTruthy();
  });

  it('a server-side failure shows its code', async () => {
    const upload = jest.fn(async () => {
      throw Object.assign(new Error('x'), { code: 'SENDER_NOT_ALLOWED' });
    });
    await render(<DroppedListView items={[dropped()]} confirm={async () => true} onUploadAnyway={upload} />);
    await fireEvent.press(screen.getByRole('button', { name: 'Upload this one anyway' }));
    expect(await screen.findByText(/SENDER_NOT_ALLOWED/)).toBeTruthy();
  });

  it('a blocked item has no upload button and says why', async () => {
    await render(
      <DroppedListView
        items={[dropped({ uploadAnywayBlocker: 'NOT_YET_SYNCED', receivedAtMs: NOW })]}
        confirm={async () => true}
        onUploadAnyway={async () => ({ duplicate: false })}
      />,
    );
    expect(screen.queryByRole('button', { name: 'Upload this one anyway' })).toBeNull();
    expect(screen.getByText('Can be uploaded after the next successful sync.')).toBeTruthy();
  });

  it('an empty list says so', async () => {
    await render(<DroppedListView items={[]} confirm={async () => true} onUploadAnyway={async () => ({ duplicate: false })} />);
    expect(screen.getByText('Nothing was kept on the phone in this period.')).toBeTruthy();
  });
});
