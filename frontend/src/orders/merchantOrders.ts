import { formatPaise } from '../lib/money'

/** A merchant's share of a paid customer order (backend MerchantOrderService.MerchantOrderView). */
export type MerchantOrder = {
  id: string
  customerOrderId: string
  merchantId: string
  merchantName: string
  status: string
  rejectionReason: 'MERCHANT' | 'DEADLINE' | null
  subtotalPaise: number
  createdAt: string
  decisionDeadline: string
  lines: { productId: string; productName: string; unitPricePaise: number; quantity: number; lineTotalPaise: number }[]
}

export const MERCHANT_ORDER_LABEL: Record<string, string> = {
  PENDING_DECISION: 'Waiting for the seller to accept',
  ACCEPTED: 'Accepted',
  REJECTED: 'Rejected',
  SHIPPED: 'Shipped',
  DELIVERED: 'Delivered',
  CANCELLED: 'Cancelled',
}

export function summary(order: MerchantOrder): string {
  const items = order.lines.map((l) => `${l.quantity} × ${l.productName}`).join(', ')
  return `${items} · ${formatPaise(order.subtotalPaise)}`
}
