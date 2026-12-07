import { describe, it, expect, vi } from 'vitest';
import { render, screen, fireEvent } from '@testing-library/react';
import { Button } from '../Button';
import { Badge } from '../Badge';
import { Card } from '../Card';
import { EmptyState } from '../EmptyState';
import { Modal } from '../Modal';
import { ConfirmDialog } from '../ConfirmDialog';
import { Skeleton, TableSkeleton } from '../Skeleton';
import { ThemeSelector } from '../ThemeSelector';
import { ThemeTray } from '../ThemeTray';
import { ThemeProvider } from '../../../context/ThemeContext';

describe('Common Component Library', () => {
  it('renders Button with variants and triggers onClick', () => {
    const handleClick = vi.fn();
    render(
      <Button variant="primary" onClick={handleClick}>
        Execute Action
      </Button>
    );

    const btn = screen.getByRole('button', { name: /execute action/i });
    expect(btn).toBeInTheDocument();
    fireEvent.click(btn);
    expect(handleClick).toHaveBeenCalledTimes(1);
  });

  it('disables Button and renders spinner when loading', () => {
    render(<Button loading>Processing</Button>);
    const btn = screen.getByRole('button');
    expect(btn).toBeDisabled();
    expect(btn.querySelector('svg.animate-spin')).toBeInTheDocument();
  });

  it('renders Badge with correct status variants and dark mode classes', () => {
    const { rerender } = render(<Badge variant="success">Synchronized</Badge>);
    const successBadge = screen.getByText('Synchronized');
    expect(successBadge).toHaveClass('text-[var(--signal-primary)]');
    expect(successBadge).toHaveClass('bg-[var(--signal-primary-tint)]');

    rerender(<Badge variant="danger">Discrepancy</Badge>);
    const dangerBadge = screen.getByText('Discrepancy');
    expect(dangerBadge).toHaveClass('text-[var(--signal-crimson)]');
    expect(dangerBadge).toHaveClass('border-[var(--signal-crimson-border)]');
  });

  it('renders Card with content children', () => {
    render(
      <Card>
        <span data-testid="card-content">Card Body</span>
      </Card>
    );
    expect(screen.getByTestId('card-content')).toBeInTheDocument();
  });

  it('renders EmptyState with action trigger', () => {
    const onAction = vi.fn();
    render(
      <EmptyState
        title="No Inventory Balances"
        description="No current stock records registered."
        actionLabel="Initialize Stock"
        onAction={onAction}
      />
    );

    expect(screen.getByText('No Inventory Balances')).toBeInTheDocument();
    expect(screen.getByText('No current stock records registered.')).toBeInTheDocument();

    const actionBtn = screen.getByRole('button', { name: /initialize stock/i });
    fireEvent.click(actionBtn);
    expect(onAction).toHaveBeenCalledTimes(1);
  });

  it('renders Modal with dialog ARIA attributes and responds to Escape, close button, and backdrop clicks', () => {
    const handleClose = vi.fn();
    const { container } = render(
      <Modal isOpen={true} onClose={handleClose} title="Triage Discrepancy" description="Verify inventory lock">
        <p>Modal Body Content</p>
      </Modal>
    );

    const dialog = screen.getByRole('dialog');
    expect(dialog).toHaveAttribute('aria-modal', 'true');
    const heading = screen.getByText('Triage Discrepancy');
    const desc = screen.getByText('Verify inventory lock');
    expect(dialog).toHaveAttribute('aria-labelledby', heading.id);
    expect(dialog).toHaveAttribute('aria-describedby', desc.id);
    expect(screen.getByText('Modal Body Content')).toBeInTheDocument();

    // Trigger escape key
    fireEvent.keyDown(window, { key: 'Escape', code: 'Escape' });
    // Trigger accessible close button
    fireEvent.click(screen.getByRole('button', { name: 'Close modal' }));
    // Trigger backdrop click
    const backdrop = container.querySelector('[aria-hidden="true"]');
    if (backdrop) fireEvent.click(backdrop);
    expect(handleClose).toHaveBeenCalledTimes(3);
  });

  it('traps modal focus, isolates background focus, and restores the trigger on close', () => {
    const handleClose = vi.fn();
    const renderModal = (isOpen: boolean) => (
      <>
        <button type="button">Open settings</button>
        <button type="button">Background action</button>
        <Modal isOpen={isOpen} onClose={handleClose} title="Settings">
          <label htmlFor="setting-name">Name</label>
          <input id="setting-name" />
          <button type="button">Save settings</button>
        </Modal>
      </>
    );

    const { rerender } = render(renderModal(false));
    const trigger = screen.getByRole('button', { name: 'Open settings' });
    const background = screen.getByRole('button', { name: 'Background action' });
    trigger.focus();
    rerender(renderModal(true));

    const close = screen.getByRole('button', { name: 'Close modal' });
    const save = screen.getByRole('button', { name: 'Save settings' });
    expect(close).toHaveFocus();

    save.focus();
    fireEvent.keyDown(document, { key: 'Tab' });
    expect(close).toHaveFocus();
    fireEvent.keyDown(document, { key: 'Tab', shiftKey: true });
    expect(save).toHaveFocus();

    background.focus();
    expect(close).toHaveFocus();
    fireEvent.keyDown(document, { key: 'Escape' });
    expect(handleClose).toHaveBeenCalledTimes(1);

    rerender(renderModal(false));
    expect(trigger).toHaveFocus();
    expect(document.body.style.overflow).not.toBe('hidden');
  });

  it('only allows the topmost dialog to handle keyboard interaction and restores focus to parent modal on nested close', () => {
    const closeFirst = vi.fn();
    const closeSecond = vi.fn();
    const renderDialogs = (secondOpen: boolean) => (
      <>
        <Modal isOpen onClose={closeFirst} title="First dialog">
          <button type="button" data-modal-initial-focus>First action</button>
        </Modal>
        <Modal isOpen={secondOpen} onClose={closeSecond} title="Second dialog">
          <button type="button">Second action</button>
        </Modal>
      </>
    );

    const { rerender } = render(renderDialogs(true));
    const dialogs = screen.getAllByRole('dialog');
    expect(dialogs[1].contains(document.activeElement)).toBe(true);
    fireEvent.keyDown(document, { key: 'Escape' });
    expect(closeFirst).not.toHaveBeenCalled();
    expect(closeSecond).toHaveBeenCalledTimes(1);
    expect(document.body.style.overflow).toBe('hidden');

    rerender(renderDialogs(false));
    expect(screen.getByRole('button', { name: 'First action' })).toHaveFocus();
    expect(document.body.style.overflow).toBe('hidden');
  });

  it('handles repeated nested open/close, parent unmount, rapid toggle, removed return target, and skips hidden/disabled/inert descendants', () => {
    const closeParent = vi.fn();
    const closeChild = vi.fn();

    // 1. Hidden, disabled, fieldset-disabled, aria-hidden, and inert descendants excluded from focus trap
    const { unmount: unmountHiddenTest } = render(
      <Modal isOpen onClose={closeParent} title="Filtered trap">
        <div hidden>
          <button type="button">Hidden attr action</button>
        </div>
        <div inert>
          <button type="button">Inert action</button>
        </div>
        <div aria-hidden="true">
          <button type="button">Aria hidden action</button>
        </div>
        <fieldset disabled>
          <button type="button">Disabled fieldset action</button>
        </fieldset>
        <button type="button" style={{ display: 'none' }}>Display none action</button>
        <button type="button" style={{ visibility: 'hidden' }}>Visibility hidden action</button>
        <button type="button">Visible action</button>
        <div inert>
          <button type="button">Trailing inert action</button>
        </div>
        <div hidden>
          <button type="button">Trailing hidden action</button>
        </div>
      </Modal>
    );
    const closeBtn = screen.getByRole('button', { name: 'Close modal' });
    const visibleBtn = screen.getByRole('button', { name: 'Visible action' });
    expect(closeBtn).toHaveFocus();
    fireEvent.keyDown(document, { key: 'Tab', shiftKey: true });
    expect(visibleBtn).toHaveFocus();
    fireEvent.keyDown(document, { key: 'Tab' });
    expect(closeBtn).toHaveFocus();
    unmountHiddenTest();
    expect(document.body.style.overflow).not.toBe('hidden');

    // 2. Repeated nested open/close & parent unmount preserves scroll lock until all close
    const renderNested = (parentMounted: boolean, childOpen: boolean) => (
      <>
        <button type="button">Outer trigger</button>
        {parentMounted && (
          <Modal isOpen onClose={closeParent} title="Parent dialog">
            <button type="button" data-modal-initial-focus>Parent button</button>
          </Modal>
        )}
        <Modal isOpen={childOpen} onClose={closeChild} title="Child dialog">
          <button type="button">Child button</button>
        </Modal>
      </>
    );

    const { rerender: rerenderNested } = render(renderNested(true, false));
    expect(screen.getByRole('button', { name: 'Parent button' })).toHaveFocus();
    rerenderNested(renderNested(true, true));
    expect(screen.getAllByRole('dialog')[1].contains(document.activeElement)).toBe(true);
    rerenderNested(renderNested(true, false));
    expect(screen.getByRole('button', { name: 'Parent button' })).toHaveFocus();
    rerenderNested(renderNested(true, true));
    expect(screen.getAllByRole('dialog')[1].contains(document.activeElement)).toBe(true);
    // Unmount parent while child remains open
    rerenderNested(renderNested(false, true));
    expect(document.body.style.overflow).toBe('hidden');
    // Close child -> parent was disconnected so safely does not throw and restores overflow
    rerenderNested(renderNested(false, false));
    expect(document.body.style.overflow).not.toBe('hidden');

    // 3. Rapid close/reopen + removed focus-return target
    const { rerender: rerenderRemoved } = render(
      <>
        <button type="button">Ephemeral trigger</button>
        <Modal isOpen={false} onClose={closeParent} title="Removed target dialog">
          <button type="button">Inner</button>
        </Modal>
      </>
    );
    screen.getByRole('button', { name: 'Ephemeral trigger' }).focus();
    rerenderRemoved(
      <>
        <button type="button">Ephemeral trigger</button>
        <Modal isOpen={true} onClose={closeParent} title="Removed target dialog">
          <button type="button">Inner</button>
        </Modal>
      </>
    );
    // Rapid close & reopen
    rerenderRemoved(
      <Modal isOpen={false} onClose={closeParent} title="Removed target dialog">
        <button type="button">Inner</button>
      </Modal>
    );
    rerenderRemoved(
      <Modal isOpen={true} onClose={closeParent} title="Removed target dialog">
        <button type="button">Inner</button>
      </Modal>
    );
    expect(screen.getByRole('button', { name: 'Close modal' })).toHaveFocus();
    rerenderRemoved(
      <Modal isOpen={false} onClose={closeParent} title="Removed target dialog">
        <button type="button">Inner</button>
      </Modal>
    );
    expect(document.body.style.overflow).not.toBe('hidden');
  });

  it('renders ConfirmDialog and responds to confirm and cancel', () => {
    const handleConfirm = vi.fn();
    const handleClose = vi.fn();

    render(
      <ConfirmDialog
        isOpen={true}
        onClose={handleClose}
        onConfirm={handleConfirm}
        title="Delete Resource"
        message="Are you sure you want to proceed?"
        confirmText="Confirm Delete"
        variant="danger"
      />
    );

    expect(screen.getByText('Delete Resource')).toBeInTheDocument();
    expect(screen.getByText('Are you sure you want to proceed?')).toBeInTheDocument();

    const confirmBtn = screen.getByRole('button', { name: /confirm delete/i });
    fireEvent.click(confirmBtn);
    expect(handleConfirm).toHaveBeenCalledTimes(1);

    const cancelBtn = screen.getByRole('button', { name: /cancel/i });
    fireEvent.click(cancelBtn);
    expect(handleClose).toHaveBeenCalledTimes(1);
  });

  it('renders Skeleton and TableSkeleton components with correct DOM structure', () => {
    const { container } = render(
      <div>
        <Skeleton className="h-6 w-24" />
        <TableSkeleton rows={3} cols={4} />
      </div>
    );

    const skeletons = container.querySelectorAll('.animate-pulse');
    expect(skeletons.length).toBeGreaterThan(0);
  });

  it('renders ThemeSelector and allows switching theme mode', () => {
    render(
      <ThemeProvider>
        <ThemeSelector />
      </ThemeProvider>
    );

    const lightBtn = screen.getByTitle(/light/i);
    const darkBtn = screen.getByTitle(/dark/i);
    const systemBtn = screen.getByTitle(/system/i);

    expect(lightBtn).toBeInTheDocument();
    expect(darkBtn).toBeInTheDocument();
    expect(systemBtn).toBeInTheDocument();

    fireEvent.click(lightBtn);
    expect(localStorage.getItem('stockguard-theme')).toBe('light');

    fireEvent.click(darkBtn);
    expect(localStorage.getItem('stockguard-theme')).toBe('dark');
  });

  it('renders ThemeTray popover, reveals menuitemradio options and switches theme', () => {
    localStorage.clear();
    render(
      <ThemeProvider>
        <ThemeTray />
      </ThemeProvider>
    );

    // Initial trigger button
    const trigger = screen.getByRole('button', { name: /theme mode/i });
    expect(trigger).toBeInTheDocument();
    expect(trigger).toHaveAttribute('aria-haspopup', 'menu');
    expect(trigger).toHaveAttribute('aria-expanded', 'false');

    // Click trigger to open popover tray
    fireEvent.click(trigger);
    expect(trigger).toHaveAttribute('aria-expanded', 'true');
    const menu = screen.getByRole('menu', { name: /mineral & signal appearance/i });
    expect(trigger).toHaveAttribute('aria-controls', menu.id);

    // Verify menu owns strictly menuitemradio elements (heading & footer are outside role="menu")
    expect(screen.getByText(/mineral & signal appearance/i)).toBeInTheDocument();
    expect(Array.from(menu.children).every((child) => child.getAttribute('role') === 'menuitemradio')).toBe(true);
    const lightOption = screen.getByRole('menuitemradio', { name: /warm mineral/i });
    const darkOption = screen.getByRole('menuitemradio', { name: /midnight mineral/i });
    const systemOption = screen.getByRole('menuitemradio', { name: /system preference/i });
    expect(lightOption).toBeInTheDocument();
    expect(darkOption).toBeInTheDocument();
    expect(systemOption).toBeInTheDocument();
    expect(systemOption).toHaveAttribute('aria-checked', 'true');

    // Select Light option and verify focus returns to trigger
    fireEvent.click(lightOption);

    expect(localStorage.getItem('stockguard-theme')).toBe('light');
    expect(trigger).toHaveAttribute('aria-expanded', 'false');
    expect(trigger).toHaveFocus();
  });

  it('supports ThemeTray keyboard navigation, multi-char type-ahead, Escape, Tab/Shift+Tab logical focus traversal, and outside click', () => {
    localStorage.setItem('stockguard-theme', 'light');
    const { unmount } = render(
      <ThemeProvider>
        <div>
          <button type="button">Before theme</button>
          <button type="button" disabled>Disabled before theme</button>
          <ThemeTray />
          <div hidden>
            <button type="button">Hidden after theme</button>
          </div>
          <button type="button" tabIndex={-1}>Unreachable after theme</button>
          <button type="button">After theme</button>
        </div>
      </ThemeProvider>
    );

    const beforeBtn = screen.getByRole('button', { name: 'Before theme' });
    const afterBtn = screen.getByRole('button', { name: 'After theme' });
    const trigger = screen.getByTestId('theme-tray-trigger');
    trigger.focus();

    // ArrowUp opens menu on the last option (System Preference)
    fireEvent.keyDown(trigger, { key: 'ArrowUp' });
    const menu = screen.getByRole('menu', { name: /mineral & signal appearance/i });
    const lightOption = screen.getByRole('menuitemradio', { name: /warm mineral/i });
    const darkOption = screen.getByRole('menuitemradio', { name: /midnight mineral/i });
    const systemOption = screen.getByRole('menuitemradio', { name: /system preference/i });
    expect(systemOption).toHaveFocus();

    // ArrowDown wraps back to first item, ArrowUp wraps back to last, Home/End navigate bounds
    fireEvent.keyDown(menu, { key: 'ArrowDown' });
    expect(lightOption).toHaveFocus();
    fireEvent.keyDown(menu, { key: 'ArrowUp' });
    expect(systemOption).toHaveFocus();
    fireEvent.keyDown(menu, { key: 'End' });
    expect(systemOption).toHaveFocus();
    fireEvent.keyDown(menu, { key: 'Home' });
    expect(lightOption).toHaveFocus();

    // Multi-character type-ahead ("m" + "i" -> Midnight Mineral, "s" + "y" -> System Preference)
    fireEvent.keyDown(menu, { key: 'm' });
    expect(darkOption).toHaveFocus();
    fireEvent.keyDown(menu, { key: 'i' });
    expect(darkOption).toHaveFocus();
    fireEvent.keyDown(menu, { key: 's' });
    fireEvent.keyDown(menu, { key: 'y' });
    expect(systemOption).toHaveFocus();

    // Escape closes without switching theme and restores focus to the trigger
    fireEvent.keyDown(menu, { key: 'Escape' });
    expect(screen.queryByRole('menu')).not.toBeInTheDocument();
    expect(trigger).toHaveFocus();
    expect(localStorage.getItem('stockguard-theme')).toBe('light');

    // ArrowDown from trigger opens selected option (Warm Mineral), navigate to Dark, click/activate
    fireEvent.keyDown(trigger, { key: 'ArrowDown' });
    expect(screen.getByRole('menuitemradio', { name: /warm mineral/i })).toHaveFocus();
    const reopenedMenu = screen.getByRole('menu');
    fireEvent.keyDown(reopenedMenu, { key: 'ArrowDown' });
    const focusedDark = screen.getByRole('menuitemradio', { name: /midnight mineral/i });
    expect(focusedDark).toHaveFocus();
    fireEvent.click(focusedDark);
    expect(localStorage.getItem('stockguard-theme')).toBe('dark');
    expect(trigger).toHaveFocus();

    // Outside mousedown closes cleanly without stealing focus back
    fireEvent.click(trigger);
    expect(screen.getByRole('menu')).toBeInTheDocument();
    fireEvent.mouseDown(afterBtn);
    expect(screen.queryByRole('menu')).not.toBeInTheDocument();

    // Tab closes the menu and moves focus forward to the next logical tab stop ("After theme")
    fireEvent.click(trigger);
    const menuForTab = screen.getByRole('menu');
    expect(screen.getByRole('menuitemradio', { name: /midnight mineral/i })).toHaveFocus();
    fireEvent.keyDown(menuForTab, { key: 'Tab', shiftKey: false });
    expect(screen.queryByRole('menu')).not.toBeInTheDocument();
    expect(afterBtn).toHaveFocus();
    expect(trigger).not.toHaveFocus();

    // Shift+Tab closes the menu and moves focus backward to the previous logical tab stop ("Before theme")
    fireEvent.click(trigger);
    const menuForShiftTab = screen.getByRole('menu');
    expect(screen.getByRole('menuitemradio', { name: /midnight mineral/i })).toHaveFocus();
    fireEvent.keyDown(menuForShiftTab, { key: 'Tab', shiftKey: true });
    expect(screen.queryByRole('menu')).not.toBeInTheDocument();
    expect(beforeBtn).toHaveFocus();
    expect(trigger).not.toHaveFocus();
    unmount();

    // Standalone boundary fallback: when no next/prev tab stop exists, focus leaves unmounted menu item onto trigger
    render(
      <ThemeProvider>
        <ThemeTray />
      </ThemeProvider>
    );
    const soloTrigger = screen.getByTestId('theme-tray-trigger');
    fireEvent.click(soloTrigger);
    fireEvent.keyDown(screen.getByRole('menu'), { key: 'Tab' });
    expect(screen.queryByRole('menu')).not.toBeInTheDocument();
    expect(soloTrigger).toHaveFocus();
    expect(document.activeElement?.isConnected).toBe(true);
  });
});
