// ApiClient.ts - Low-level HTTP client: sends the signed-in user's access token (SPEC-0097)
import axios, { AxiosInstance, AxiosRequestConfig, AxiosResponse, InternalAxiosRequestConfig } from 'axios';
import { AuthService } from './AuthService';

export interface ApiClientConfig {
  baseURL: string;
  timeout?: number;
  maxRetries?: number;
}

export class ApiClient {
  private axiosInstance: AxiosInstance;
  private authService: AuthService;

  constructor(config: ApiClientConfig) {
    this.authService = AuthService.getInstance();

    this.axiosInstance = axios.create({
      baseURL: config.baseURL,
      timeout: config.timeout || 30000,
      headers: {
        'Content-Type': 'application/json',
      },
      // A list is a repeated parameter, a=1&a=2, as the query API reads it (SPEC-0170)
      paramsSerializer: { indexes: null },
    });

    // Request interceptor - the access token oms-core requires (SPEC-0097)
    this.axiosInstance.interceptors.request.use(
      async (config: InternalAxiosRequestConfig) => {
        const token = await this.authService.getAccessToken();
        if (token) {
          config.headers.Authorization = `Bearer ${token}`;
        }
        return config;
      },
      (error: any) => {
        console.error('[ApiClient] Request interceptor error:', error);
        return Promise.reject(error);
      }
    );

    // Response interceptor - on 401 the token is no longer accepted: sign in again (once for a burst
    // of parallel requests) instead of showing the failure as data; the request still fails.
    this.axiosInstance.interceptors.response.use(
      (response: any) => response,
      (error: any) => {
        if (error.response?.status === 401) {
          void this.authService.signInAgain();
        }
        console.error('[ApiClient] Error:', error.message);
        console.error('[ApiClient] Error response status:', error.response?.status);
        return Promise.reject(error);
      }
    );
  }

  public async get<T>(url: string, config?: AxiosRequestConfig): Promise<T> {
    const response: AxiosResponse<T> = await this.axiosInstance.get(url, config);
    return response.data;
  }

  public async post<T>(url: string, data?: any, config?: AxiosRequestConfig): Promise<T> {
    const response: AxiosResponse<T> = await this.axiosInstance.post(url, data, config);
    return response.data;
  }

  public async put<T>(url: string, data?: any, config?: AxiosRequestConfig): Promise<T> {
    const response: AxiosResponse<T> = await this.axiosInstance.put(url, data, config);
    return response.data;
  }

  public async delete<T>(url: string, config?: AxiosRequestConfig): Promise<T> {
    const response: AxiosResponse<T> = await this.axiosInstance.delete(url, config);
    return response.data;
  }
}
