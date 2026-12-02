import { describe, expect, it } from 'vitest';
import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { PasswordField } from '@/components/PasswordField';

function renderField(error?: string) {
  render(
    <PasswordField
      id="password"
      label="Password"
      placeholder="Your password"
      registration={{ name: 'password', onChange: async () => {}, onBlur: async () => {}, ref: () => {} }}
      error={error}
      disabled={false}
    >
      <p>requirements</p>
    </PasswordField>
  );
  return userEvent.setup();
}

describe('PasswordField', () => {
  it('hides the password until the toggle is pressed, and hides it again', async () => {
    const user = renderField();
    const input = screen.getByLabelText('Password');

    expect(input).toHaveAttribute('type', 'password');
    await user.click(screen.getByRole('button'));
    expect(input).toHaveAttribute('type', 'text');
    await user.click(screen.getByRole('button'));
    expect(input).toHaveAttribute('type', 'password');
  });

  it('shows the children and the error under the input', () => {
    renderField('Password is required');

    expect(screen.getByText('requirements')).toBeInTheDocument();
    expect(screen.getByText('Password is required')).toBeInTheDocument();
    expect(screen.getByLabelText('Password').className).toContain('border-red-300');
  });

  it('shows no error and a neutral border when the value is valid', () => {
    renderField();

    expect(screen.getByLabelText('Password').className).toContain('border-gray-300');
  });
});
