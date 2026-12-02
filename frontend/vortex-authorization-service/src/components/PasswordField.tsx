import { ReactNode, useState } from 'react';
import { UseFormRegisterReturn } from 'react-hook-form';
import { Eye, EyeOff, Lock } from 'lucide-react';

interface PasswordFieldProps {
  id: string;
  label: string;
  placeholder: string;
  registration: UseFormRegisterReturn;
  error?: string;
  disabled: boolean;
  // Shown between the input and the error message (the live requirement list of the new password)
  children?: ReactNode;
}

// Password input with the lock icon and the show/hide toggle, shared by registration and password reset
export function PasswordField({
  id,
  label,
  placeholder,
  registration,
  error,
  disabled,
  children,
}: Readonly<PasswordFieldProps>) {
  const [visible, setVisible] = useState(false);

  return (
    <div>
      <label htmlFor={id} className="block text-sm font-medium text-gray-700 mb-2">
        {label}
      </label>
      <div className="relative">
        <div className="absolute inset-y-0 left-0 pl-3 flex items-center pointer-events-none">
          <Lock className="h-5 w-5 text-gray-400" />
        </div>
        <input
          id={id}
          type={visible ? 'text' : 'password'}
          autoComplete="new-password"
          {...registration}
          className={`
            block w-full pl-10 pr-10 py-3 border rounded-lg shadow-xs
            placeholder-gray-400 focus:outline-hidden focus:ring-2 focus:ring-primary-500
            focus:border-primary-500 transition-colors
            ${error ? 'border-red-300' : 'border-gray-300'}
          `}
          placeholder={placeholder}
          disabled={disabled}
        />
        <button
          type="button"
          className="absolute inset-y-0 right-0 pr-3 flex items-center"
          onClick={() => setVisible(!visible)}
          disabled={disabled}
        >
          {visible ? (
            <EyeOff className="h-5 w-5 text-gray-400 hover:text-gray-600" />
          ) : (
            <Eye className="h-5 w-5 text-gray-400 hover:text-gray-600" />
          )}
        </button>
      </div>

      {children}

      {error && <p className="mt-1 text-sm text-red-600">{error}</p>}
    </div>
  );
}
